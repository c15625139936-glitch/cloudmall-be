-- ============================================================
-- cloudmall-be · 毕业作业：PM 侧 28 条验收断言 → 可执行 SQL
--
-- 跑法：mysql -u root < sql/stage6-assertions.sql
--
-- 规则：每条断言是一个 SELECT。**查出 0 行 = 通过；查出 1 行以上 = 有毛病。**
-- 编号 ①–㉘：其中 ① ② ㉗ 是 stage6-explain.sql 里那 3 条（这里收进完整版），
-- 其余 25 条是补齐的。
--
-- 数据是刻意造的：共埋了 19 处 bug，跑完对着文末「期望结果」逐条核。
-- ============================================================

DROP DATABASE IF EXISTS cloudmall_assert;
CREATE DATABASE cloudmall_assert DEFAULT CHARACTER SET utf8mb4;
USE cloudmall_assert;

-- ============================================================
-- 零、表结构
-- ============================================================

CREATE TABLE sku_stock (
  sku_id       VARCHAR(32) NOT NULL,
  central_qty  INT NOT NULL COMMENT '中央库存',
  sale_qty     INT NOT NULL COMMENT '可售 = 中央 - 预占',
  reserved_qty INT NOT NULL COMMENT '预占',
  sold_qty     INT NOT NULL COMMENT '已售',
  PRIMARY KEY (sku_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE wh_stock (
  sku_id VARCHAR(32) NOT NULL,
  wh     VARCHAR(16) NOT NULL,
  qty    INT NOT NULL,
  PRIMARY KEY (sku_id, wh)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE stock_reservation (
  res_id     VARCHAR(32) NOT NULL,
  order_no   VARCHAR(32) NOT NULL,
  sku_id     VARCHAR(32) NOT NULL,
  wh         VARCHAR(16) NOT NULL,
  qty        INT NOT NULL,
  status     VARCHAR(16) NOT NULL COMMENT 'RESERVED/DEDUCTED/RELEASED',
  created_at DATETIME NOT NULL,
  PRIMARY KEY (res_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE order_hdr (
  order_no    VARCHAR(32) NOT NULL,
  uid         BIGINT NOT NULL,
  item_amount BIGINT NOT NULL COMMENT '商品金额合计（分）',
  freight     BIGINT NOT NULL COMMENT '运费（分）',
  discount    BIGINT NOT NULL COMMENT '优惠（分）',
  pay_amount  BIGINT NOT NULL COMMENT '实付（分）',
  status      VARCHAR(16) NOT NULL,
  idem_key    VARCHAR(64) NOT NULL,
  created_at  DATETIME NOT NULL,
  PRIMARY KEY (order_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE order_item (
  order_no       VARCHAR(32) NOT NULL,
  sku_id         VARCHAR(32) NOT NULL,
  unit_price     BIGINT NOT NULL COMMENT '原价快照（分）',
  quantity       INT NOT NULL,
  item_amount    BIGINT NOT NULL COMMENT 'unit_price * quantity',
  discount_alloc BIGINT NOT NULL DEFAULT 0 COMMENT '分摊到本行的优惠',
  pay_amount     BIGINT NOT NULL COMMENT '行实付 = item_amount - discount_alloc',
  PRIMARY KEY (order_no, sku_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE order_status_log (
  id          BIGINT NOT NULL AUTO_INCREMENT,
  order_no    VARCHAR(32) NOT NULL,
  from_status VARCHAR(16) NOT NULL,
  to_status   VARCHAR(16) NOT NULL,
  created_at  DATETIME NOT NULL,
  PRIMARY KEY (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE pay_txn (
  txn_id         VARCHAR(32) NOT NULL,
  order_no       VARCHAR(32) NOT NULL,
  channel_txn_id VARCHAR(64) NOT NULL COMMENT '渠道流水号（幂等键）',
  amount         BIGINT NOT NULL,
  status         VARCHAR(16) NOT NULL COMMENT 'SUCCESS/FAILED',
  created_at     DATETIME NOT NULL,
  PRIMARY KEY (txn_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE account (
  uid     BIGINT NOT NULL,
  balance BIGINT NOT NULL COMMENT '分',
  PRIMARY KEY (uid)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE account_entry (
  id       BIGINT NOT NULL AUTO_INCREMENT,
  uid      BIGINT NOT NULL,
  biz_no   VARCHAR(32) NOT NULL,
  amount   BIGINT NOT NULL COMMENT '正=入账 负=出账',
  created_at DATETIME NOT NULL,
  PRIMARY KEY (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE settle_bill (
  order_no   VARCHAR(32) NOT NULL,
  commission BIGINT NOT NULL COMMENT '应结佣金',
  settle     BIGINT NOT NULL COMMENT '实际结算',
  reversed   BIGINT NOT NULL DEFAULT 0 COMMENT '已冲回',
  PRIMARY KEY (order_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE promo_apply (
  order_no           VARCHAR(32) NOT NULL,
  promo_id           VARCHAR(16) NOT NULL,
  participate_amount BIGINT NOT NULL COMMENT 'Scope 筛后的参与金额',
  discount_total     BIGINT NOT NULL COMMENT '本次优惠总额',
  hit                TINYINT NOT NULL COMMENT '1=命中 0=未命中',
  PRIMARY KEY (order_no, promo_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE promo_alloc (
  order_no VARCHAR(32) NOT NULL,
  sku_id   VARCHAR(32) NOT NULL,
  alloc    BIGINT NOT NULL COMMENT '分摊到本行的优惠',
  PRIMARY KEY (order_no, sku_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE fulfill (
  order_no VARCHAR(32) NOT NULL,
  mode     VARCHAR(16) NOT NULL COMMENT 'EXPRESS/CITY/SELF_PICKUP/NATIONAL/NONE',
  wh       VARCHAR(16) NOT NULL,
  PRIMARY KEY (order_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- ============================================================
-- 一、造数（bug 就埋在这里，别改）
-- ============================================================

-- S1 正常；S2 中央 100 但 Σ仓 90；S3 中央 50 但 Σ仓 47、可售 45≠47、已售 5 与流水不符；
-- S4 预占 8 > 中央 5，且可售为负
INSERT INTO sku_stock (sku_id, central_qty, sale_qty, reserved_qty, sold_qty) VALUES
  ('S1', 100, 100, 0, 2),
  ('S2', 100, 100, 0, 0),
  ('S3',  50,  45, 3, 5),
  ('S4',   5,  -3, 8, 0);

INSERT INTO wh_stock (sku_id, wh, qty) VALUES
  ('S1', '深圳', 60), ('S1', '广州', 40),
  ('S2', '深圳', 75), ('S2', '广州', 15),
  ('S3', '深圳', 47),
  ('S4', '深圳',  5);

INSERT INTO stock_reservation (res_id, order_no, sku_id, wh, qty, status, created_at) VALUES
  ('R-1',     'O1', 'S1', '深圳', 2, 'DEDUCTED', '2026-12-01 10:00:00'),
  ('R-OLD-1', 'O2', 'S3', '深圳', 3, 'RESERVED', '2026-11-20 10:00:00'),
  ('R-2',     'O3', 'S1', '深圳', 1, 'RELEASED', '2026-12-01 11:00:00');

-- O3/O4 行实付与「项金额-分摊」对不上；O5 分摊合计 1476≠1500；O6 特价行被分摊；
-- O7 与 O1 同 uid+idem_key（幂等键重复）
INSERT INTO order_hdr (order_no, uid, item_amount, freight, discount, pay_amount, status, idem_key, created_at) VALUES
  ('O1', 1001, 11800,    0, 1500, 10300, 'COMPLETED', 'K-1001-1', '2026-12-01 10:00:00'),
  ('O2', 1002,  5900, 1500,    0,  7400, 'PAID',      'K-1002-1', '2026-12-02 10:00:00'),
  ('O3', 1003,  5900,    0,    0,  5800, 'PAID',      'K-1003-1', '2026-12-03 10:00:00'),
  ('O4', 1004,  5900,    0, 2000,  4900, 'SHIPPED',   'K-1004-1', '2026-12-04 10:00:00'),
  ('O5', 1005, 11400,    0, 1500,  9900, 'PAID',      'K-1005-1', '2026-12-05 10:00:00'),
  ('O6', 1006, 10000,    0, 1500,  8500, 'PAID',      'K-1006-1', '2026-12-06 10:00:00'),
  ('O7', 1001,  5900,    0,    0,  5900, 'UNPAID',    'K-1001-1', '2026-12-07 10:00:00'),
  ('O8', 1008,  5900, 1500,    0,  7400, 'COMPLETED', 'K-1008-1', '2026-12-08 10:00:00'),
  ('O9', 1009,  5900,    0,    0,  5900, 'COMPLETED', 'K-1009-1', '2026-12-09 10:00:00');

INSERT INTO order_item (order_no, sku_id, unit_price, quantity, item_amount, discount_alloc, pay_amount) VALUES
  ('O1', 'S1',  5900, 2, 11800, 1500, 10300),
  ('O2', 'S1',  5900, 1,  5900,    0,  5900),
  ('O3', 'S1',  5900, 1,  5900,    0,  5800),
  ('O4', 'S1',  5900, 1,  5900, 2000,  4900),
  ('O5', 'S1',  5900, 1,  5900,  776,  5124),
  ('O5', 'S1C', 5500, 1,  5500,  700,  4800),
  ('O6', 'S1',  5900, 1,  5900, 1200,  4700),
  ('O6', 'SP',  4100, 1,  4100,  300,  3800),
  ('O7', 'S1',  5900, 1,  5900,    0,  5900),
  ('O8', 'S1',  5900, 1,  5900,    0,  5900),
  ('O9', 'S1',  5900, 1,  5900,    0,  5900);

-- O8 有一条 COMPLETED -> SHIPPED（终态回退）
INSERT INTO order_status_log (order_no, from_status, to_status, created_at) VALUES
  ('O1', 'UNPAID',    'PAID',      '2026-12-01 10:01:00'),
  ('O1', 'PAID',      'SHIPPED',   '2026-12-01 18:00:00'),
  ('O1', 'SHIPPED',   'COMPLETED', '2026-12-03 09:00:00'),
  ('O2', 'UNPAID',    'PAID',      '2026-12-02 10:01:00'),
  ('O8', 'UNPAID',    'PAID',      '2026-12-08 10:01:00'),
  ('O8', 'PAID',      'SHIPPED',   '2026-12-08 18:00:00'),
  ('O8', 'SHIPPED',   'COMPLETED', '2026-12-10 09:00:00'),
  ('O8', 'COMPLETED', 'SHIPPED',   '2026-12-11 09:00:00');

-- CH-9 同一渠道流水进来两次都 SUCCESS
INSERT INTO pay_txn (txn_id, order_no, channel_txn_id, amount, status, created_at) VALUES
  ('TX-1', 'O1', 'CH-1', 10300, 'SUCCESS', '2026-12-01 10:01:00'),
  ('TX-2', 'O2', 'CH-2',  7400, 'SUCCESS', '2026-12-02 10:01:00'),
  ('TX-3', 'O3', 'CH-3',  5800, 'SUCCESS', '2026-12-03 10:01:00'),
  ('TX-4', 'O4', 'CH-4',  4900, 'SUCCESS', '2026-12-04 10:01:00'),
  ('TX-5', 'O5', 'CH-5',  9900, 'SUCCESS', '2026-12-05 10:01:00'),
  ('TX-6', 'O6', 'CH-6',  8500, 'SUCCESS', '2026-12-06 10:01:00'),
  ('TX-8', 'O8', 'CH-8',  7400, 'SUCCESS', '2026-12-08 10:01:00'),
  ('TX-9', 'O9', 'CH-9',  5900, 'SUCCESS', '2026-12-09 10:01:00'),
  ('TX-10','O9', 'CH-9',  5900, 'SUCCESS', '2026-12-09 10:01:05');

-- uid=1008 的余额比流水少 100（埋的 bug）
INSERT INTO account (uid, balance) VALUES
  (1001, 10300), (1002, 7400), (1003, 5800), (1004, 4900),
  (1005, 9900), (1006, 8500), (1008, 7300), (1009, 11800);

INSERT INTO account_entry (uid, biz_no, amount, created_at) VALUES
  (1001, 'O1', 10300, '2026-12-01 10:01:00'),
  (1002, 'O2',  7400, '2026-12-02 10:01:00'),
  (1003, 'O3',  5800, '2026-12-03 10:01:00'),
  (1004, 'O4',  4900, '2026-12-04 10:01:00'),
  (1005, 'O5',  9900, '2026-12-05 10:01:00'),
  (1006, 'O6',  8500, '2026-12-06 10:01:00'),
  (1008, 'O8',  7400, '2026-12-08 10:01:00'),
  (1009, 'O9',  5900, '2026-12-09 10:01:00'),
  (1009, 'O9',  5900, '2026-12-09 10:01:05');

-- O9 冲回 400 > 结算 295 → 净额 -105
INSERT INTO settle_bill (order_no, commission, settle, reversed) VALUES
  ('O1', 295, 295, 100),
  ('O2', 148, 148,   0),
  ('O9', 295, 295, 400);

INSERT INTO promo_apply (order_no, promo_id, participate_amount, discount_total, hit) VALUES
  ('O1', 'P1', 11800, 1500, 1),
  ('O5', 'P1', 11400, 1500, 1),
  ('O6', 'P1', 10000, 1500, 1),
  ('O2', 'P1',  5900,    0, 0);

INSERT INTO promo_alloc (order_no, sku_id, alloc) VALUES
  ('O1', 'S1', 1500),
  ('O5', 'S1',  776), ('O5', 'S1C', 700),
  ('O6', 'S1', 1200), ('O6', 'SP',  300);

-- O4 的履约仓「北京」没有 S1 的库存；O7 是 NONE（无货）却建了履约单
INSERT INTO fulfill (order_no, mode, wh) VALUES
  ('O1', 'EXPRESS',    '深圳'),
  ('O2', 'NATIONAL',   '广州'),
  ('O3', 'EXPRESS',    '深圳'),
  ('O4', 'EXPRESS',    '北京'),
  ('O5', 'EXPRESS',    '深圳'),
  ('O6', 'EXPRESS',    '深圳'),
  ('O7', 'NONE',       '深圳'),
  ('O8', 'EXPRESS',    '深圳'),
  ('O9', 'NATIONAL',   '广州');


-- ============================================================
-- 二、28 条断言
-- ============================================================

SELECT '=========== A. 库存（①–⑥）===========' AS section;

SELECT '① 中央 = Σ各仓' AS check_name, s.sku_id, s.central_qty, COALESCE(w.sum_qty, 0) AS sum_wh,
       s.central_qty - COALESCE(w.sum_qty, 0) AS diff
FROM sku_stock s
LEFT JOIN (SELECT sku_id, SUM(qty) AS sum_qty FROM wh_stock GROUP BY sku_id) w ON w.sku_id = s.sku_id
WHERE s.central_qty <> COALESCE(w.sum_qty, 0);

SELECT '② 可售 = 中央 - 预占' AS check_name, sku_id, sale_qty,
       central_qty - reserved_qty AS expect_sale,
       sale_qty - (central_qty - reserved_qty) AS diff
FROM sku_stock
WHERE sale_qty <> central_qty - reserved_qty;

SELECT '③ 可售不得为负' AS check_name, sku_id, sale_qty
FROM sku_stock WHERE sale_qty < 0;

SELECT '④ 预占不得超中央' AS check_name, sku_id, central_qty, reserved_qty
FROM sku_stock WHERE reserved_qty > central_qty;

SELECT '⑤ 无幽灵占用（RESERVED 超 30 分钟未终结）' AS check_name, res_id, order_no, sku_id,
       TIMESTAMPDIFF(MINUTE, created_at, NOW()) AS minutes_held
FROM stock_reservation
WHERE status = 'RESERVED'
  AND created_at < DATE_SUB(NOW(), INTERVAL 30 MINUTE);

SELECT '⑥ 已售数 = DEDUCTED 预占之和' AS check_name, s.sku_id, s.sold_qty,
       COALESCE(d.sum_qty, 0) AS deducted_qty
FROM sku_stock s
LEFT JOIN (SELECT sku_id, SUM(qty) AS sum_qty FROM stock_reservation
           WHERE status = 'DEDUCTED' GROUP BY sku_id) d ON d.sku_id = s.sku_id
WHERE s.sold_qty <> COALESCE(d.sum_qty, 0);


SELECT '=========== B. 订单（⑦–⑫）===========' AS section;

SELECT '⑦ 行实付 = 项金额 - 行分摊' AS check_name, order_no, sku_id, item_amount, discount_alloc,
       pay_amount, (item_amount - discount_alloc) AS expect_pay
FROM order_item WHERE pay_amount <> item_amount - discount_alloc;

SELECT '⑧ 项金额 = 原价 x 数量' AS check_name, order_no, sku_id, unit_price, quantity, item_amount
FROM order_item WHERE item_amount <> unit_price * quantity;

SELECT '⑨ 订单实付 = Σ行实付 + 运费' AS check_name, h.order_no, h.pay_amount,
       COALESCE(i.pay, 0) + h.freight AS expect_pay
FROM order_hdr h
LEFT JOIN (SELECT order_no, SUM(pay_amount) AS pay FROM order_item GROUP BY order_no) i
  ON i.order_no = h.order_no
WHERE h.pay_amount <> COALESCE(i.pay, 0) + h.freight;

SELECT '⑩ 无非法状态迁移（终态不得回退）' AS check_name, order_no, from_status, to_status, created_at
FROM order_status_log
WHERE from_status IN ('COMPLETED', 'CLOSED', 'CANCELLED');

SELECT '⑪ 幂等键唯一（uid + key 只能有一条订单）' AS check_name, uid, idem_key, COUNT(*) AS cnt
FROM order_hdr GROUP BY uid, idem_key HAVING COUNT(*) > 1;

SELECT '⑫ 已支付订单必须有成功支付流水' AS check_name, h.order_no, h.status
FROM order_hdr h
WHERE h.status IN ('PAID', 'SHIPPED', 'COMPLETED')
  AND NOT EXISTS (SELECT 1 FROM pay_txn t WHERE t.order_no = h.order_no AND t.status = 'SUCCESS');


SELECT '=========== C. 资金（⑬–⑳）===========' AS section;

SELECT '⑬ 分账净额 >= 0' AS check_name, order_no, commission, settle, reversed, settle - reversed AS net
FROM settle_bill WHERE settle - reversed < 0;

SELECT '⑭ 结算额 <= 应结佣金' AS check_name, order_no, commission, settle
FROM settle_bill WHERE settle > commission;

SELECT '⑮ 冲回累计 <= 结算额' AS check_name, order_no, settle, reversed
FROM settle_bill WHERE reversed > settle;

SELECT '⑯ 佣金不得为负' AS check_name, order_no, commission
FROM settle_bill WHERE commission < 0;

SELECT '⑰ 同一渠道流水只入账一次' AS check_name, channel_txn_id, COUNT(*) AS cnt, SUM(amount) AS sum_amount
FROM pay_txn WHERE status = 'SUCCESS'
GROUP BY channel_txn_id HAVING COUNT(*) > 1;

SELECT '⑱ 每单成功支付只对应一条账务流水' AS check_name, t.order_no, COUNT(e.id) AS entry_cnt
FROM pay_txn t
LEFT JOIN account_entry e ON e.biz_no = t.order_no
WHERE t.status = 'SUCCESS'
GROUP BY t.order_no HAVING COUNT(e.id) <> 1;

SELECT '⑲ 余额 = Σ账务流水' AS check_name, a.uid, a.balance, COALESCE(e.sum_amt, 0) AS expect_balance
FROM account a
LEFT JOIN (SELECT uid, SUM(amount) AS sum_amt FROM account_entry GROUP BY uid) e ON e.uid = a.uid
WHERE a.balance <> COALESCE(e.sum_amt, 0);

SELECT '⑳ 支付金额 <= 订单实付' AS check_name, t.order_no, t.amount, h.pay_amount
FROM pay_txn t JOIN order_hdr h ON h.order_no = t.order_no
WHERE t.status = 'SUCCESS' AND t.amount > h.pay_amount;


SELECT '=========== D. 促销（㉑–㉕）===========' AS section;

SELECT '㉑ 分摊合计 = 优惠总额' AS check_name, p.order_no, p.discount_total,
       COALESCE(a.sum_alloc, 0) AS sum_alloc
FROM promo_apply p
LEFT JOIN (SELECT order_no, SUM(alloc) AS sum_alloc FROM promo_alloc GROUP BY order_no) a
  ON a.order_no = p.order_no
WHERE p.hit = 1 AND p.discount_total <> COALESCE(a.sum_alloc, 0);

SELECT '㉒ 单行分摊 <= 该行金额' AS check_name, a.order_no, a.sku_id, a.alloc, i.item_amount
FROM promo_alloc a
JOIN order_item i ON i.order_no = a.order_no AND i.sku_id = a.sku_id
WHERE a.alloc > i.item_amount;

SELECT '㉓ 被 Scope 排除的行分摊必须为 0（特价行）' AS check_name, order_no, sku_id, alloc
FROM promo_alloc WHERE sku_id LIKE 'SP%' AND alloc <> 0;

SELECT '㉔ 未命中的促销不得有分摊' AS check_name, p.order_no, p.promo_id,
       COALESCE(a.sum_alloc, 0) AS sum_alloc
FROM promo_apply p
LEFT JOIN (SELECT order_no, SUM(alloc) AS sum_alloc FROM promo_alloc GROUP BY order_no) a
  ON a.order_no = p.order_no
WHERE p.hit = 0 AND COALESCE(a.sum_alloc, 0) <> 0;

SELECT '㉕ 参与金额 <= 商品金额合计' AS check_name, p.order_no, p.participate_amount, h.item_amount
FROM promo_apply p JOIN order_hdr h ON h.order_no = p.order_no
WHERE p.participate_amount > h.item_amount;


SELECT '=========== E. 履约（㉖–㉘）===========' AS section;

SELECT '㉖ 已支付的订单必须有履约单' AS check_name, h.order_no, COUNT(f.order_no) AS cnt
FROM order_hdr h LEFT JOIN fulfill f ON f.order_no = h.order_no
WHERE h.status IN ('PAID', 'SHIPPED', 'COMPLETED')
GROUP BY h.order_no HAVING COUNT(f.order_no) = 0;

SELECT '㉗ 无可用履约（NONE）不得建履约单' AS check_name, order_no, mode
FROM fulfill WHERE mode = 'NONE';

SELECT '㉘ 履约仓必须有订单内某个 SKU 的库存记录' AS check_name, f.order_no, f.wh,
       (SELECT GROUP_CONCAT(DISTINCT i.sku_id) FROM order_item i WHERE i.order_no = f.order_no) AS skus
FROM fulfill f
WHERE f.mode <> 'NONE'
  AND NOT EXISTS (
    SELECT 1 FROM order_item i
    JOIN wh_stock w ON w.sku_id = i.sku_id AND w.wh = f.wh
    WHERE i.order_no = f.order_no
  );


-- ============================================================
-- 三、期望结果（19 处 bug，一行不差才是对的）
-- ============================================================
--
--  ①  2 行   S2(diff 10)、S3(diff 3)
--  ②  1 行   S3  sale=45 expect=47 diff=-2
--  ③  1 行   S4  sale=-3
--  ④  1 行   S4  central=5 reserved=8
--  ⑤  1 行   R-OLD-1  minutes_held≈47600（一个月前）
--  ⑥  1 行   S3  sold=5 deducted=0
--  ⑦  2 行   O3(5800 vs 5900)、O4(4900 vs 3900)
--  ⑧  0 行
--  ⑨  1 行   O5  pay=9900 而 Σ行实付=9924
--  ⑩  1 行   O8  COMPLETED -> SHIPPED
--  ⑪  1 行   uid=1001 K-1001-1 cnt=2
--  ⑫  0 行
--  ⑬  1 行   O9  net=-105
--  ⑭  0 行
--  ⑮  1 行   O9  settle=295 reversed=400
--  ⑯  0 行
--  ⑰  1 行   CH-9 cnt=2
--  ⑱  1 行   O9  entry_cnt=2
--  ⑲  1 行   uid=1008 balance=7300 expect=7400
--  ⑳  0 行
--  ㉑  1 行   O5  total=1500 sum_alloc=1476
--  ㉒  0 行
--  ㉓  1 行   O6/SP alloc=300
--  ㉔  0 行
--  ㉕  0 行
--  ㉖  0 行
--  ㉗  1 行   O7 mode=NONE
--  ㉘  1 行   O4 wh=北京
--
-- 合计 19 条命中。注意三组"连锁反应"——这是断言体系最重要的性质：
--   · O9 的重复入账（⑰）→ 连带 ⑱ 也报（一条流水对应两条账务）
--   · O5 的分摊不平（㉑）→ 连带 ⑨ 也报（行实付合计 ≠ 订单实付）
--   · S3 的中央≠Σ仓（①）→ 连带 ② 也报（可售是按错误的中央算的）
-- 一个根因会被多条断言同时抓到，这是好事：断言之间的交叉验证能帮你定位根因。

SELECT '========== 28 条跑完：逐条对照上面期望，0 行 = 通过 ==========' AS done;
