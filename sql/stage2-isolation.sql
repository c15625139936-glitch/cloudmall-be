-- ============================================================
-- 阶段二 · 隔离级别实测（在本机 MySQL 上跑，需要两个终端）
--
-- 这个脚本只负责「建库建表、放一条初始数据」。
-- 四组实验必须用两个交互式会话交替执行，批处理脚本做不到「A 不提交、B 去读」。
--
-- 准备：
--   mysql -u root -p < sql/stage2-isolation.sql
--   然后用两个终端各自 `mysql -u root -p cloudmall_iso`
-- ============================================================

CREATE DATABASE IF NOT EXISTS cloudmall_iso DEFAULT CHARSET utf8mb4;
USE cloudmall_iso;

DROP TABLE IF EXISTS account;
CREATE TABLE account (
  id      INT PRIMARY KEY,
  owner   VARCHAR(32) NOT NULL,
  balance INT NOT NULL
) ENGINE = InnoDB;

INSERT INTO account VALUES (1, 'zhangsan', 100);

DROP TABLE IF EXISTS order_row;
CREATE TABLE order_row (
  id     INT PRIMARY KEY AUTO_INCREMENT,
  amount INT NOT NULL
) ENGINE = InnoDB;

-- 起始 3 条，方便实验三观察「幻读」
INSERT INTO order_row (amount) VALUES (10), (20), (30);

SELECT '准备完成：account 余额 100，order_row 3 行' AS ready;
SELECT @@transaction_isolation AS mysql默认隔离级别;
