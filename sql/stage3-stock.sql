-- ============================================================
-- 阶段三 · 三层库存表结构 + 四条对账 SQL
--
-- 这张脚本有两个作用：
--   1. 给你 PM 侧的表结构一个后端视角的对照（同一套字段，换成分层）
--   2. 四条 SELECT 是「能自动抓 bug 的 SQL」——不是查数据，是查账
--
-- 跑法：mysql -u root < sql/stage3-stock.sql
-- ============================================================

CREATE DATABASE IF NOT EXISTS cloudmall_be DEFAULT CHARSET utf8mb4;
USE cloudmall_be;

-- ---------- 第三层：仓库库存（货在哪） ----------
DROP TABLE IF EXISTS wh_stock;
CREATE TABLE wh_stock (
  sku_id       VARCHAR(32) NOT NULL,
  warehouse_id VARCHAR(16) NOT NULL,
  qty          INT NOT NULL DEFAULT 0,
  version      INT NOT NULL DEFAULT 0,
  PRIMARY KEY (sku_id, warehouse_id)
) ENGINE = InnoDB;

-- ---------- 第一/二层：可售 + 中央（能不能卖 / 还有多少） ----------
DROP TABLE IF EXISTS sku_stock;
CREATE TABLE sku_stock (
  sku_id       VARCHAR(32) PRIMARY KEY,
  central_qty  INT NOT NULL,
  sale_qty     INT NOT NULL,
  reserved_qty INT NOT NULL DEFAULT 0,
  sold_qty     INT NOT NULL DEFAULT 0,
  version      INT NOT NULL DEFAULT 0
) ENGINE = InnoDB;

-- ---------- 预占流水：超时扫描的唯一依据 ----------
DROP TABLE IF EXISTS stock_reservation;
CREATE TABLE stock_reservation (
  id         BIGINT PRIMARY KEY AUTO_INCREMENT,
  order_no   VARCHAR(32) NOT NULL,
  sku_id     VARCHAR(32) NOT NULL,
  qty        INT NOT NULL,
  status     VARCHAR(16) NOT NULL,          -- RESERVED / DEDUCTED / RELEASED
  created_at DATETIME NOT NULL,
  UNIQUE KEY uk_order_sku (order_no, sku_id)
) ENGINE = InnoDB;

-- ---------- 造三条数据：一条平、两条故意坏 ----------
DELETE FROM wh_stock;
DELETE FROM sku_stock;
DELETE FROM stock_reservation;

INSERT INTO wh_stock (sku_id, warehouse_id, qty) VALUES
  ('S1', 'SZ', 60), ('S1', 'GZ', 40),      -- S1 合计 100，应该平
  ('S2', 'SZ', 60), ('S2', 'GZ', 30),      -- S2 合计 90，中央写 100 → 坏
  ('S3', 'SZ', 50);                        -- S3 合计 50

INSERT INTO sku_stock (sku_id, central_qty, sale_qty, reserved_qty, sold_qty) VALUES
  ('S1', 100, 100, 0, 0),                  -- 平
  ('S2', 100, 100, 0, 0),                  -- 中央≠Σ仓 → 坏
  ('S3', 50, 45, 3, 2);                    -- 45 ≠ 50-3=47 → 坏

INSERT INTO stock_reservation (order_no, sku_id, qty, status, created_at) VALUES
  ('O-OLD-1', 'S3', 3, 'RESERVED', NOW() - INTERVAL 2 HOUR),   -- 幽灵占用候选
  ('O-NEW-1', 'S1', 1, 'RESERVED', NOW());                     -- 刚下的，正常

-- ============================================================
-- 四条对账 SQL：它们查的不是数据，是「账」
-- ============================================================

-- ① I1 破坏：中央库存 ≠ 各仓之和（货丢了或被重复计数）
SELECT '① 中央≠Σ仓' AS check_name, s.sku_id,
       s.central_qty AS central, COALESCE(SUM(w.qty), 0) AS sum_wh,
       s.central_qty - COALESCE(SUM(w.qty), 0) AS diff
FROM sku_stock s
LEFT JOIN wh_stock w ON w.sku_id = s.sku_id
GROUP BY s.sku_id, s.central_qty
HAVING s.central_qty <> COALESCE(SUM(w.qty), 0);

-- ② I2 破坏：可售 ≠ 中央 − 预占（预占漏记 / 重复释放）
SELECT '② 可售≠中央-预占' AS check_name, sku_id,
       sale_qty AS sale, central_qty - reserved_qty AS expect,
       sale_qty - (central_qty - reserved_qty) AS diff
FROM sku_stock
WHERE sale_qty <> central_qty - reserved_qty;   -- 没有 GROUP BY 时不能用 HAVING 引裸列，必须用 WHERE

-- ③ 负数：任何一层出现负数，说明扣减越界（阶段二 B10 的写法能挡住）
SELECT '③ 出现负数' AS check_name, sku_id, central_qty, sale_qty, reserved_qty, sold_qty
FROM sku_stock
WHERE central_qty < 0 OR sale_qty < 0 OR reserved_qty < 0 OR sold_qty < 0;

-- ④ 幽灵占用：预占超过 30 分钟还没终结（守恒查不出来，只能靠扫描）
SELECT '④ 幽灵占用' AS check_name, order_no, sku_id, qty, status,
       TIMESTAMPDIFF(MINUTE, created_at, NOW()) AS minutes_held
FROM stock_reservation
WHERE status = 'RESERVED'
  AND created_at < NOW() - INTERVAL 30 MINUTE;

-- ============================================================
-- 期望结果：① 出 S2（diff=10）  ② 出 S3（diff=-2）
--          ③ 空  ④ 出 O-OLD-1（约 120 分钟）
-- 如果你跑出来 ①② 都是空，说明造数据段被改过 —— 对账 SQL 本身没被验证过
-- ============================================================
