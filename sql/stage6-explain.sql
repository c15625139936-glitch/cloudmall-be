-- ============================================================
-- 阶段六 · 慢查询与分表（在你本机 MySQL 8 上跑，VM 上没有 MySQL）
--
-- 跑法：
--   mysql -u root < sql/stage6-explain.sql
--   （密码非空就 mysql -u root -p）
--
-- 这个文件只动自己建的库 cloudmall_perf，不碰 cloudmall / cloudmall_iso
-- ============================================================

DROP DATABASE IF EXISTS cloudmall_perf;
CREATE DATABASE cloudmall_perf DEFAULT CHARACTER SET utf8mb4;
USE cloudmall_perf;

-- ------------------------------------------------------------
-- 一、建表：列名都写出来（这就是「禁止 SELECT *」的正面示范）
-- ------------------------------------------------------------
CREATE TABLE order_t (
  id         BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  uid        BIGINT          NOT NULL,
  order_no   VARCHAR(32)     NOT NULL,
  status     VARCHAR(16)     NOT NULL,
  amount     BIGINT          NOT NULL COMMENT '分',
  created_at DATETIME        NOT NULL,
  PRIMARY KEY (id),
  KEY idx_uid_created (uid, created_at),
  KEY idx_order_no (order_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='performance 实验表（不是业务表）';

-- 造 2 万行（MySQL 8 的递归 CTE 最少 1000 深度起步，这里放开到 21000）
SET SESSION cte_max_recursion_depth = 21000;
INSERT INTO order_t (uid, order_no, status, amount, created_at)
WITH RECURSIVE seq(n) AS (
  SELECT 1
  UNION ALL
  SELECT n + 1 FROM seq WHERE n < 20000
)
SELECT
  n % 5000,
  CONCAT('O', LPAD(n, 8, '0')),
  ELT(n % 3 + 1, 'PAID', 'SHIPPED', 'COMPLETED'),
  5900 + (n % 7),
  DATE_ADD('2026-01-01 00:00:00', INTERVAL (n % 300) DAY)
FROM seq;

ANALYZE TABLE order_t;

-- order_t2：同样 2 万行，但只有一个单列索引 (created_at)。
-- 为什么要两张表：失效 2（函数包裹）必须在「created_at 有索引」的列上演示，
-- 而失效 3（最左前缀）必须在「created_at 没有独立索引」的表上演示，两者不能共用一张表。
CREATE TABLE order_t2 LIKE order_t;
ALTER TABLE order_t2 DROP INDEX idx_uid_created;
ALTER TABLE order_t2 ADD KEY idx_created (created_at);
INSERT INTO order_t2 SELECT * FROM order_t;
ANALYZE TABLE order_t2;

SELECT '① 建表完成' AS check_name, COUNT(*) AS rows_t1 FROM order_t;
SELECT '① 建表完成' AS check_name, COUNT(*) AS rows_t2 FROM order_t2;


-- ============================================================
-- 二、索引失效四连（每组都是「坏的 vs 好的」，看 type 和 rows）
-- ============================================================

SELECT '========== 失效 1：隐式类型转换 ==========' AS title;
-- 坏：order_no 是 varchar，传数字 → MySQL 把列转成数字比较，索引失效
EXPLAIN SELECT id, amount FROM order_t WHERE order_no = 12345;
-- 好：传字符串 → ref
EXPLAIN SELECT id, amount FROM order_t WHERE order_no = 'O00012345';

SELECT '========== 失效 2：函数包裹列（在 order_t2 上，created_at 有单列索引） ==========' AS title;
-- 坏：DATE(created_at) 让列失去可比性 → 无法定位，只能扫全部
EXPLAIN SELECT id FROM order_t2 WHERE DATE(created_at) = '2026-03-01';
-- 好：改成范围 → range，rows 掉到几十
EXPLAIN SELECT id FROM order_t2 WHERE created_at >= '2026-03-01 00:00:00'
                                  AND created_at <  '2026-03-02 00:00:00';

SELECT '========== 失效 3：不满足最左前缀（在 order_t 上，只有复合索引） ==========' AS title;
-- 复合索引是 (uid, created_at)，跳过 uid 直接用 created_at → 无法定位：
-- 如果查询列全在索引里，MySQL 会用 type=index（扫整个索引）；
-- 否则就是 type=ALL（扫整张表）。两种都是"全量"，看 rows 就知道
EXPLAIN SELECT id FROM order_t WHERE created_at > '2026-06-01 00:00:00';
-- 带上最左列 → range
EXPLAIN SELECT id FROM order_t WHERE uid = 42 AND created_at > '2026-06-01 00:00:00';

SELECT '========== 失效 4：SELECT * 破掉覆盖索引 ==========' AS title;
-- 坏：要全部列 → 必须回表
EXPLAIN SELECT * FROM order_t WHERE uid = 42;
-- 好：只取索引里有的列 → Extra 出现 Using index
EXPLAIN SELECT uid, created_at FROM order_t WHERE uid = 42;

SELECT '========== 附：索引选择性的量化 ==========' AS title;
-- 一个索引值域越接近总行数，选择性越好（1 是理想值）
SELECT 'idx_uid_created' AS idx, COUNT(DISTINCT uid) AS distinct_val, COUNT(*) AS total,
       ROUND(COUNT(DISTINCT uid) / COUNT(*), 4) AS selectivity FROM order_t;


-- ============================================================
-- 三、uid % 16 分表：16 张结构相同的表
-- ============================================================

DROP PROCEDURE IF EXISTS mk_order_shards;
DELIMITER //
CREATE PROCEDURE mk_order_shards()
BEGIN
  DECLARE i INT DEFAULT 0;
  WHILE i < 16 DO
    SET @ddl = CONCAT('CREATE TABLE IF NOT EXISTS order_', LPAD(i, 2, '0'), ' LIKE order_t');
    PREPARE st FROM @ddl;
    EXECUTE st;
    DEALLOCATE PREPARE st;
    SET i = i + 1;
  END WHILE;
END //
DELIMITER ;

CALL mk_order_shards();

SELECT '② 分表建成' AS check_name,
       COUNT(*) AS shard_tables
FROM information_schema.tables
WHERE table_schema = 'cloudmall_perf' AND table_name REGEXP '^order_[0-9]{2}$';

-- 把 order_t 的数据按 uid % 16 灌进去（用 16 条 INSERT ... SELECT，最简单直白）
INSERT INTO order_00 SELECT * FROM order_t WHERE uid % 16 = 0;
INSERT INTO order_01 SELECT * FROM order_t WHERE uid % 16 = 1;
INSERT INTO order_02 SELECT * FROM order_t WHERE uid % 16 = 2;
INSERT INTO order_03 SELECT * FROM order_t WHERE uid % 16 = 3;
INSERT INTO order_04 SELECT * FROM order_t WHERE uid % 16 = 4;
INSERT INTO order_05 SELECT * FROM order_t WHERE uid % 16 = 5;
INSERT INTO order_06 SELECT * FROM order_t WHERE uid % 16 = 6;
INSERT INTO order_07 SELECT * FROM order_t WHERE uid % 16 = 7;
INSERT INTO order_08 SELECT * FROM order_t WHERE uid % 16 = 8;
INSERT INTO order_09 SELECT * FROM order_t WHERE uid % 16 = 9;
INSERT INTO order_10 SELECT * FROM order_t WHERE uid % 16 = 10;
INSERT INTO order_11 SELECT * FROM order_t WHERE uid % 16 = 11;
INSERT INTO order_12 SELECT * FROM order_t WHERE uid % 16 = 12;
INSERT INTO order_13 SELECT * FROM order_t WHERE uid % 16 = 13;
INSERT INTO order_14 SELECT * FROM order_t WHERE uid % 16 = 14;
INSERT INTO order_15 SELECT * FROM order_t WHERE uid % 16 = 15;

-- 分布检查：每片行数应该差不多（uid 是 0..4999，%16 = 每片 312 或 313）
SELECT '③ 分片行数分布' AS check_name,
       MIN(cnt) AS min_rows, MAX(cnt) AS max_rows, SUM(cnt) AS total_rows
FROM (
  SELECT (SELECT COUNT(*) FROM order_00) AS cnt UNION ALL
  SELECT COUNT(*) FROM order_01 UNION ALL SELECT COUNT(*) FROM order_02 UNION ALL
  SELECT COUNT(*) FROM order_03 UNION ALL SELECT COUNT(*) FROM order_04 UNION ALL
  SELECT COUNT(*) FROM order_05 UNION ALL SELECT COUNT(*) FROM order_06 UNION ALL
  SELECT COUNT(*) FROM order_07 UNION ALL SELECT COUNT(*) FROM order_08 UNION ALL
  SELECT COUNT(*) FROM order_09 UNION ALL SELECT COUNT(*) FROM order_10 UNION ALL
  SELECT COUNT(*) FROM order_11 UNION ALL SELECT COUNT(*) FROM order_12 UNION ALL
  SELECT COUNT(*) FROM order_13 UNION ALL SELECT COUNT(*) FROM order_14 UNION ALL
  SELECT COUNT(*) FROM order_15
) t;

-- 单分片查询：算号 → 只打一张表
-- uid 用的是数据里真实存在的 42（42 % 16 = 10 → order_10），
-- 别用 123456：造数范围是 0..4999，查一个不存在的 uid 永远是 0 行，看不出路由对不对
SELECT '④ 按 uid 路由（uid=42 → order_10）' AS check_name, COUNT(*) AS rows_hit
FROM order_10 WHERE uid = 42;


-- ============================================================
-- 四、三条业务断言（把 PM 侧的验收断言翻成 SQL）
-- 这一节故意造两行坏数据，跑完你要能说出「哪条断言抓到了它」
-- ============================================================

CREATE TABLE order_item (
  id            BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  order_no      VARCHAR(32) NOT NULL,
  sku_id        VARCHAR(32) NOT NULL,
  unit_price    BIGINT NOT NULL COMMENT '原价快照，分',
  quantity      INT    NOT NULL,
  item_amount   BIGINT NOT NULL COMMENT 'unit_price * quantity',
  discount_alloc BIGINT NOT NULL DEFAULT 0 COMMENT '分摊到本行的优惠',
  pay_amount    BIGINT NOT NULL COMMENT '行实付 = item_amount - discount_alloc',
  PRIMARY KEY (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

INSERT INTO order_item (order_no, sku_id, unit_price, quantity, item_amount, discount_alloc, pay_amount) VALUES
  ('O00000001', 'S1001-黑-M', 5900, 2, 11800,  776, 11024),  -- 正常
  ('O00000001', 'S1001-白-M', 5500, 1,  5500,  724,  4776),  -- 正常
  ('O00000002', 'S1001-黑-M', 5900, 1,  5900,    0,  5800),  -- 坏 1：实付 5800 但没优惠，平白少了 100
  ('O00000003', 'S1001-黑-M', 5900, 1,  5900, 2000,  4900);  -- 坏 2：优惠 2000 但实付只扣 1000

CREATE TABLE settle_bill (
  order_no   VARCHAR(32) NOT NULL,
  commission BIGINT NOT NULL COMMENT '应结佣金',
  settle     BIGINT NOT NULL COMMENT '实际结算',
  reversed   BIGINT NOT NULL DEFAULT 0 COMMENT '已冲回',
  PRIMARY KEY (order_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

INSERT INTO settle_bill (order_no, commission, settle, reversed) VALUES
  ('O00000001', 295, 295, 100),   -- 正常：净 195
  ('O00000009', 295, 295, 400);   -- 坏 3：冲回超过结算额，净额变负数

SELECT '⑤ 断言1：行实付 = item_amount - discount_alloc' AS check_name,
       order_no, sku_id, item_amount, discount_alloc, pay_amount,
       (item_amount - discount_alloc) AS expect_pay
FROM order_item
WHERE pay_amount <> item_amount - discount_alloc;

SELECT '⑥ 断言2：分账净额 >= 0' AS check_name,
       order_no, commission, settle, reversed, (settle - reversed) AS net
FROM settle_bill
WHERE settle - reversed < 0;

SELECT '⑦ 断言3：不存在负数实付行' AS check_name,
       order_no, sku_id, pay_amount
FROM order_item
WHERE pay_amount < 0;

SELECT '========== 期望：⑤ 出 2 行（O00000002 / O00000003），⑥ 出 1 行（O00000009），⑦ 空 ==========' AS expect;
