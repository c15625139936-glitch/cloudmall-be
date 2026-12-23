#!/usr/bin/env bash
# ============================================================
# cloudmall-be 自动校验
#
# 用法：
#   bash scripts/verify.sh stage1
#   bash scripts/verify.sh all
#
# 兼容性：必须能在 macOS 自带 bash 3.2.57 下运行。
#   规则一：变量后紧跟中文或全角符号时，一律写 ${var}
#   规则二：禁用 bash 4+ 语法（关联数组 / mapfile / ${var,,} / &>> / wait -n）
# ============================================================
set -u

ROOT=$(cd "$(dirname "$0")/.." && pwd)
cd "${ROOT}" || exit 1

PASS=0
FAIL=0

ok()    { printf '  \033[32m✓\033[0m %s\n' "$1"; PASS=$((PASS + 1)); }
bad()   { printf '  \033[31m✗\033[0m %s\n' "$1"; FAIL=$((FAIL + 1)); }
title() { printf '\n\033[1m【%s】%s\033[0m\n' "$1" "$2"; }

need_file() {
  if [ -f "$1" ]; then ok "存在 ${1}"; else bad "缺失 ${1}"; fi
}

# 看程序输出里有没有某段文本
has() {
  local desc="$1" pat="$2"
  if printf '%s' "${OUT}" | grep -qF "${pat}"; then
    ok "${desc}"
  else
    bad "${desc}（没找到「${pat}」）"
  fi
}

# ============================================================
# 阶段一：并发与线程池
# ============================================================
stage1() {
  printf '\n══════════════════════════════════════════════════════\n'
  printf '\033[1m  阶段一：并发与线程池（超卖 / CAS / 锁 / 线程池 / 拼团）\033[0m\n'
  printf '══════════════════════════════════════════════════════\n'

  title 1 "交付物"
  need_file "docs/stage1-concurrency.md"
  need_file "acceptance/stage1-验收.md"
  need_file "acceptance/stage1-答案.md"
  need_file "src/main/java/com/cloudmall/stage1/SkuStock.java"
  need_file "src/main/java/com/cloudmall/stage1/Seckill.java"
  need_file "src/main/java/com/cloudmall/stage1/ThreadPoolLab.java"
  need_file "src/main/java/com/cloudmall/stage1/GroupBuy.java"
  need_file "src/main/java/com/cloudmall/stage1/Main.java"

  title 2 "编译"
  if ! command -v javac >/dev/null 2>&1; then
    bad "没有 javac，先装 JDK（brew install openjdk@17）"
    printf '\n\033[31m  依赖缺失，后续跳过\033[0m\n\n'
    printf '  \033[31m未通过：%s 项通过，%s 项失败\033[0m\n\n' "${PASS}" "${FAIL}"
    exit 1
  fi
  rm -rf out
  mkdir -p out
  SRC_LIST=$(find src -name '*.java')
  # shellcheck disable=SC2086
  if javac -encoding UTF-8 -d out ${SRC_LIST} 2>/tmp/cloudmall_javac.log; then
    ok "javac 编译通过"
  else
    bad "javac 编译失败"
    tail -5 /tmp/cloudmall_javac.log
    printf '\n  \033[31m未通过：%s 项通过，%s 项失败\033[0m\n\n' "${PASS}" "${FAIL}"
    exit 1
  fi

  title 3 "运行"
  OUT=$(java -cp out com.cloudmall.stage1.Main 2>&1)
  if printf '%s' "${OUT}" | grep -q "阶段一结束"; then
    ok "Main 正常跑完"
  else
    bad "Main 未正常结束"
    printf '%s\n' "${OUT}" | tail -20
  fi

  title 4 "七组实验都在"
  has "E0 环境行" "[E0]"
  has "E1a 朴素实现第 1 次" "[E1a]"
  has "E1b 朴素实现第 2 次" "[E1b]"
  has "E1c 朴素实现第 3 次" "[E1c]"
  has "E1y 放大窗口版" "[E1y]"
  has "E2 CAS" "[E2]"
  has "E3 全局锁" "[E3]"
  has "E4 分段锁" "[E4]"
  has "E3vsE4 吞吐比" "[E3vsE4]"
  has "E5 线程池" "[E5]"
  has "E6 拼团人数守恒" "[E6]"
  has "E7 关团 vs 成团" "[E7]"

  title 5 "关键数字对不对"
  if printf '%s' "${OUT}" | grep "\[E1y\]" | grep -q "oversold=YES"; then
    ok "E1y 复现超卖（oversold=YES）"
  else
    bad "E1y 没复现超卖 —— 环境异常或实现被改了"
  fi

  if printf '%s' "${OUT}" | grep "\[E1y\]" | grep -q "rounds="; then
    ok "E1y 多轮重试机制在位（rounds=k 诚实交代第几轮命中）"
  else
    bad "E1y 缺 rounds= —— 单轮跑不中就会误判环境异常"
  fi

  has "E2 CAS 不超卖" "[E2] AtomicInteger CAS        sold=100 left=0 oversold=NO"

  if printf '%s' "${OUT}" | grep "\[E5\]" | grep -q "接受=18 拒绝=82"; then
    ok "E5 线程池 18 接受 / 82 拒绝"
  else
    bad "E5 数字不对：应为 接受=18 拒绝=82（core2+queue10+max8）"
  fi

  if printf '%s' "${OUT}" | grep "\[E6\]" | grep -q "成功=3"; then
    ok "E6 拼团恰好 3 人成功（人数守恒）"
  else
    bad "E6 人数不守恒"
  fi

  if printf '%s' "${OUT}" | grep "\[E7\]" | grep -q "一致=OK"; then
    ok "E7 关团与成团不会双成功"
  else
    bad "E7 出现双成功或状态矛盾"
  fi

  title 6 "手册与验收单"
  local kw
  for kw in "原子性" "可见性" "有序性" "竞态" "饱和策略" "CAS" "分段锁" "拼团"; do
    if grep -q "${kw}" "docs/stage1-concurrency.md" 2>/dev/null; then
      ok "手册覆盖「${kw}」"
    else
      bad "手册缺「${kw}」"
    fi
  done

  local grp
  for grp in "A 组" "B 组" "C 组"; do
    if grep -q "${grp}" "acceptance/stage1-验收.md" 2>/dev/null; then
      ok "验收单含「${grp}」"
    else
      bad "验收单缺「${grp}」"
    fi
  done
}

# ============================================================
# 阶段二：Spring 容器与事务
# ============================================================
stage2() {
  printf '\n══════════════════════════════════════════════════════\n'
  printf '\033[1m  阶段二：Spring 容器与事务（8 步生命周期 / 代理事务 / 隔离级别）\033[0m\n'
  printf '══════════════════════════════════════════════════════\n'

  title 1 "交付物"
  need_file "docs/00-api-contract.md"
  need_file "docs/stage2-spring-tx.md"
  need_file "acceptance/stage2-验收.md"
  need_file "acceptance/stage2-答案.md"
  need_file "sql/stage2-isolation.sql"
  need_file "src/main/java/com/cloudmall/stage2/MiniIoC.java"
  need_file "src/main/java/com/cloudmall/stage2/TxDemo.java"
  need_file "src/main/java/com/cloudmall/stage2/Stage2Main.java"

  title 2 "编译"
  if ! command -v javac >/dev/null 2>&1; then
    bad "没有 javac，先装 JDK（brew install openjdk@17）"
    printf '\n\033[31m  依赖缺失，后续跳过\033[0m\n\n'
    printf '  \033[31m未通过：%s 项通过，%s 项失败\033[0m\n\n' "${PASS}" "${FAIL}"
    exit 1
  fi
  rm -rf out
  mkdir -p out
  SRC_LIST=$(find src -name '*.java')
  # shellcheck disable=SC2086
  if javac -encoding UTF-8 -d out ${SRC_LIST} 2>/tmp/cloudmall_javac.log; then
    ok "javac 编译通过"
  else
    bad "javac 编译失败"
    tail -5 /tmp/cloudmall_javac.log
    printf '\n  \033[31m未通过：%s 项通过，%s 项失败\033[0m\n\n' "${PASS}" "${FAIL}"
    exit 1
  fi

  title 3 "运行"
  OUT=$(java -cp out com.cloudmall.stage2.Stage2Main 2>&1)
  if printf '%s' "${OUT}" | grep -q "阶段二结束"; then
    ok "Stage2Main 正常跑完"
  else
    bad "Stage2Main 未正常结束"
    printf '%s\n' "${OUT}" | tail -20
  fi

  title 4 "六组实验都在"
  has "S0 环境行" "[S0]"
  has "S1 生命周期" "[S1]"
  has "S2 正常事务" "[S2]"
  has "S3 自调用" "[S3]"
  has "S4 吞异常" "[S4]"
  has "S5 循环依赖" "[S5]"
  has "S6 隔离级别" "[S6]"

  title 5 "关键行为对不对"
  if printf '%s' "${OUT}" | grep "\[S1\]" | grep -q "生命周期(8步)"; then
    ok "S1 生命周期恰好 8 步"
  else
    bad "S1 步数不对：应为 8 步"
  fi
  if printf '%s' "${OUT}" | grep "\[S1\]" | grep -q "顺序正确=OK"; then
    ok "S1 instantiate 最先、destroy 最后"
  else
    bad "S1 顺序错乱（检查 MiniIoC 是否被改）"
  fi
  if printf '%s' "${OUT}" | grep "\[S2\]" | grep -q "实际生效=YES"; then
    ok "S2 正常路径事务生效"
  else
    bad "S2 正常路径都不生效 —— 代理写坏了"
  fi
  if printf '%s' "${OUT}" | grep "\[S3\]" | grep -q "★失效"; then
    ok "S3 自调用必须失效"
  else
    bad "S3 变正常了 —— 说明代理被改成「非代理调用也开事务」，教学点消失"
  fi
  if printf '%s' "${OUT}" | grep "\[S4\]" | grep -q "★失效"; then
    ok "S4 吞异常必须提交（失效）"
  else
    bad "S4 变正常了 —— 检查 TxDemo 的 catch 分支"
  fi

  title 6 "手册覆盖"
  local kw
  for kw in "生命周期" "BeanPostProcessor" "自调用" "循环依赖" "隔离级别" "脏读" "幻读" "rollbackFor"; do
    if grep -q "${kw}" "docs/stage2-spring-tx.md" 2>/dev/null; then
      ok "手册覆盖「${kw}」"
    else
      bad "手册缺「${kw}」"
    fi
  done

  title 7 "接口契约（三方对齐）"
  for kw in "traceId" "Idempotency-Key" "extrenJson" "30001"; do
    if grep -q "${kw}" "docs/00-api-contract.md" 2>/dev/null; then
      ok "契约含「${kw}」"
    else
      bad "契约缺「${kw}」"
    fi
  done

  title 8 "验收单与答案"
  local grp
  for grp in "A 组" "B 组" "C 组"; do
    if grep -q "${grp}" "acceptance/stage2-验收.md" 2>/dev/null; then
      ok "验收单含「${grp}」"
    else
      bad "验收单缺「${grp}」"
    fi
  done
  if grep -q "89" "acceptance/stage2-答案.md" 2>/dev/null; then
    ok "答案含 A4 的关键数字（89）"
  else
    bad "答案缺 A4 结论"
  fi
}

# ============================================================
# 阶段三：商品域与三层库存
# ============================================================
stage3() {
  printf '\n══════════════════════════════════════════════════════\n'
  printf '\033[1m  阶段三：商品域与三层库存（SPU/SKU / 预占扣减释放 / 守恒 / 幽灵占用 / 调拨）\033[0m\n'
  printf '══════════════════════════════════════════════════════\n'

  title 1 "交付物"
  need_file "docs/stage3-product-stock.md"
  need_file "acceptance/stage3-验收.md"
  need_file "acceptance/stage3-答案.md"
  need_file "sql/stage3-stock.sql"
  need_file "src/main/java/com/cloudmall/stage3/Sku.java"
  need_file "src/main/java/com/cloudmall/stage3/StockLedger.java"
  need_file "src/main/java/com/cloudmall/stage3/Stage3Main.java"

  title 2 "编译"
  if ! command -v javac >/dev/null 2>&1; then
    bad "没有 javac，先装 JDK（brew install openjdk@17）"
    printf '\n  \033[31m未通过：%s 项通过，%s 项失败\033[0m\n\n' "${PASS}" "${FAIL}"
    exit 1
  fi
  rm -rf out
  mkdir -p out
  SRC_LIST=$(find src -name '*.java')
  # shellcheck disable=SC2086
  if javac -encoding UTF-8 -d out ${SRC_LIST} 2>/tmp/cloudmall_javac.log; then
    ok "javac 编译通过"
  else
    bad "javac 编译失败"
    tail -5 /tmp/cloudmall_javac.log
    printf '\n  \033[31m未通过：%s 项通过，%s 项失败\033[0m\n\n' "${PASS}" "${FAIL}"
    exit 1
  fi

  title 3 "运行"
  OUT=$(java -cp out com.cloudmall.stage3.Stage3Main 2>&1)
  if printf '%s' "${OUT}" | grep -q "阶段三结束"; then
    ok "Stage3Main 正常跑完"
  else
    bad "Stage3Main 未正常结束"
    printf '%s\n' "${OUT}" | tail -20
  fi

  title 4 "实验行都在"
  has "T0 环境行" "[T0]"
  has "T1 SPU/SKU" "[T1]"
  has "T2 初始三层" "[T2]"
  has "T3 预占" "[T3]"
  has "T4 支付扣减" "[T4]"
  has "T5 取消释放" "[T5]"
  has "T6 幽灵占用" "[T6]"
  has "T7 超时扫描" "[T7]"
  has "T8 并发预占" "[T8]"
  has "T9 调拨" "[T9]"

  title 5 "关键数字对不对"
  if printf '%s' "${OUT}" | grep "\[T4\]" | grep -q "中央=98 可售=98 预占=0 已售=2"; then
    ok "T4 支付后 可售=98（没有双重扣减成 96）"
  else
    bad "T4 可售不对：应为 98，若是 96 说明支付时又减了一次 sale"
  fi
  if printf '%s' "${OUT}" | grep "\[T6\]" | grep -q "可售=93"; then
    ok "T6 幽灵占用后可售=93 且守恒仍 OK"
  else
    bad "T6 数字不对：应为 可售=93 预占=5"
  fi
  if printf '%s' "${OUT}" | grep "\[T7\]" | grep -q "释放=5 件"; then
    ok "T7 超时扫描释放 5 件"
  else
    bad "T7 没释放 5 件"
  fi
  if printf '%s' "${OUT}" | grep "\[T8\]" | grep -q "成功=50 失败=50"; then
    ok "T8 100 线程抢 50 件 → 50/50（reserve 原子）"
  else
    bad "T8 不是 50/50 —— 预占有竞态"
  fi
  if printf '%s' "${OUT}" | grep "\[T9\]" | grep -q "中央=98 可售=98"; then
    ok "T9 调拨不改总量（中央仍 98）"
  else
    bad "T9 调拨把中央改了 —— I1 会被破"
  fi
  if ! printf '%s' "${OUT}" | grep -q "守恒=BROKEN"; then
    ok "全程没有出现 守恒=BROKEN"
  else
    bad "出现 守恒=BROKEN —— 有一步漏改字段"
  fi

  title 6 "手册覆盖"
  local kw
  for kw in "SPU" "SKU" "三层库存" "不变量" "预占" "扣减" "释放" "幽灵占用" "调拨" "TTL"; do
    if grep -q "${kw}" "docs/stage3-product-stock.md" 2>/dev/null; then
      ok "手册覆盖「${kw}」"
    else
      bad "手册缺「${kw}」"
    fi
  done

  title 7 "对账 SQL"
  for kw in "central_qty" "sale_qty" "reserved_qty" "wh_stock" "stock_reservation" "RESERVED"; do
    if grep -q "${kw}" "sql/stage3-stock.sql" 2>/dev/null; then
      ok "SQL 含「${kw}」"
    else
      bad "SQL 缺「${kw}」"
    fi
  done

  title 8 "验收单与答案"
  local grp
  for grp in "A 组" "B 组" "C 组"; do
    if grep -q "${grp}" "acceptance/stage3-验收.md" 2>/dev/null; then
      ok "验收单含「${grp}」"
    else
      bad "验收单缺「${grp}」"
    fi
  done
  if grep -q "90" "acceptance/stage3-答案.md" 2>/dev/null && grep -q "98" "acceptance/stage3-答案.md" 2>/dev/null; then
    ok "答案含 A2 关键数字（90 / 98）"
  else
    bad "答案缺 A2 结论"
  fi
}

# ============================================================
# 阶段四：交易·资金·履约·促销
# ============================================================
stage4() {
  printf '\n══════════════════════════════════════════════════════\n'
  printf '\033[1m  阶段四：交易·资金·履约·促销（幂等 / 回调重放 / 状态机 / 分账 / 履约路由 / 促销三模型）\033[0m\n'
  printf '══════════════════════════════════════════════════════\n'

  title 1 "交付物"
  need_file "docs/stage4-trade-fund-fulfill-promo.md"
  need_file "acceptance/stage4-验收.md"
  need_file "acceptance/stage4-答案.md"
  need_file "src/main/java/com/cloudmall/stage4/OrderFlow.java"
  need_file "src/main/java/com/cloudmall/stage4/Settle.java"
  need_file "src/main/java/com/cloudmall/stage4/FulfillmentRouter.java"
  need_file "src/main/java/com/cloudmall/stage4/Promotion.java"
  need_file "src/main/java/com/cloudmall/stage4/Stage4Main.java"

  title 2 "编译"
  if ! command -v javac >/dev/null 2>&1; then
    bad "没有 javac，先装 JDK（brew install openjdk@17）"
    printf '\n  \033[31m未通过：%s 项通过，%s 项失败\033[0m\n\n' "${PASS}" "${FAIL}"
    exit 1
  fi
  rm -rf out
  mkdir -p out
  SRC_LIST=$(find src -name '*.java')
  # shellcheck disable=SC2086
  if javac -encoding UTF-8 -d out ${SRC_LIST} 2>/tmp/cloudmall_javac.log; then
    ok "javac 编译通过"
  else
    bad "javac 编译失败"
    tail -5 /tmp/cloudmall_javac.log
    printf '\n  \033[31m未通过：%s 项通过，%s 项失败\033[0m\n\n' "${PASS}" "${FAIL}"
    exit 1
  fi

  title 3 "运行"
  OUT=$(java -cp out com.cloudmall.stage4.Stage4Main 2>&1)
  if printf '%s' "${OUT}" | grep -q "阶段四结束"; then
    ok "Stage4Main 正常跑完"
  else
    bad "Stage4Main 未正常结束"
    printf '%s\n' "${OUT}" | tail -20
  fi

  title 4 "实验行都在"
  has "P0 环境行" "[P0]"
  has "P1 幂等提交" "[P1]"
  has "P2 回调重放" "[P2]"
  has "P3 状态机" "[P3]"
  has "P4 分账三快照" "[P4]"
  has "P5 拼团口径" "[P5]"
  has "P6 履约路由" "[P6]"
  has "P7 促销 Scope" "[P7]"
  has "P8 促销分摊" "[P8]"

  title 5 "关键数字对不对"
  if printf '%s' "${OUT}" | grep "\[P1\]" | grep -q "实际创建=1"; then
    ok "P1 同一幂等键只建 1 张订单"
  else
    bad "P1 建了多张订单 —— 幂等失效"
  fi
  if printf '%s' "${OUT}" | grep "\[P2\]" | grep -q "入账次数=1 余额=7400分"; then
    ok "P2 回调 5 次只入账 1 次，余额 7400"
  else
    bad "P2 重复入账 —— 回调重放没挡住"
  fi
  if printf '%s' "${OUT}" | grep "\[P3\]" | grep -q "\-> OK"; then
    ok "P3 合法迁移通过 + 非法 3 条全拒"
  else
    bad "P3 状态机有漏 —— 非法迁移被放过"
  fi
  if printf '%s' "${OUT}" | grep "\[P4\]" | grep -q "净=195 勾稽=OK"; then
    ok "P4 分账净额 195（295-100）"
  else
    bad "P4 分账净额不对"
  fi
  if printf '%s' "${OUT}" | grep "\[P5\]" | grep -q "3\*(5900+1500)=22200"; then
    ok "P5 拼团 3*(59+15)=222"
  else
    bad "P5 拼团口径不对（漏乘运费？）"
  fi
  if printf '%s' "${OUT}" | grep "\[P6\]" | grep -q "路由正确=OK"; then
    ok "P6 四模式齐全 + 无货拒单"
  else
    bad "P6 履约路由有误"
  fi
  if printf '%s' "${OUT}" | grep "\[P7\]" | grep -q "参与=5900 命中=NO"; then
    ok "P7 参与金额 5900、不命中（Scope 排除特价）"
  else
    bad "P7 参与金额不对 —— 特价商品被算进门槛了"
  fi
  if printf '%s' "${OUT}" | grep "\[P8\]" | grep -q "分摊守恒=OK"; then
    ok "P8 分摊合计 == 优惠（最大余数法）"
  else
    bad "P8 分摊不平 —— 差一分也是资损"
  fi

  title 6 "手册覆盖"
  local kw
  for kw in "幂等" "回调重放" "状态机" "三快照" "分账" "履约四模式" "Scope" "Condition" "Action" "分摊"; do
    if grep -q "${kw}" "docs/stage4-trade-fund-fulfill-promo.md" 2>/dev/null; then
      ok "手册覆盖「${kw}」"
    else
      bad "手册缺「${kw}」"
    fi
  done

  title 7 "验收单与答案"
  local grp
  for grp in "A 组" "B 组" "C 组"; do
    if grep -q "${grp}" "acceptance/stage4-验收.md" 2>/dev/null; then
      ok "验收单含「${grp}」"
    else
      bad "验收单缺「${grp}」"
    fi
  done
  if grep -q "776" "acceptance/stage4-答案.md" 2>/dev/null; then
    ok "答案含 A5 分摊（776 / 724）"
  else
    bad "答案缺 A5 分摊结论"
  fi
}

# ============================================================
# 阶段五：服务治理（注册发现 + 熔断降级）
# ============================================================
stage5() {
  printf '\n══════════════════════════════════════════════════════\n'
  printf '\033[1m  阶段五：服务治理（30s续约 / 90s剔除 / 自我保护 / 客户端缓存 / 熔断三态）\033[0m\n'
  printf '══════════════════════════════════════════════════════\n'

  title 1 "交付物"
  need_file "docs/stage5-registry-circuitbreaker.md"
  need_file "acceptance/stage5-验收.md"
  need_file "acceptance/stage5-答案.md"
  need_file "src/main/java/com/cloudmall/stage5/MiniRegistry.java"
  need_file "src/main/java/com/cloudmall/stage5/CircuitBreaker.java"
  need_file "src/main/java/com/cloudmall/stage5/Stage5Main.java"

  title 2 "编译"
  if ! command -v javac >/dev/null 2>&1; then
    bad "没有 javac，先装 JDK（brew install openjdk@17）"
    printf '\n  \033[31m未通过：%s 项通过，%s 项失败\033[0m\n\n' "${PASS}" "${FAIL}"
    exit 1
  fi
  rm -rf out
  mkdir -p out
  SRC_LIST=$(find src -name '*.java')
  # shellcheck disable=SC2086
  if javac -encoding UTF-8 -d out ${SRC_LIST} 2>/tmp/cloudmall_javac.log; then
    ok "javac 编译通过"
  else
    bad "javac 编译失败"
    tail -5 /tmp/cloudmall_javac.log
    printf '\n  \033[31m未通过：%s 项通过，%s 项失败\033[0m\n\n' "${PASS}" "${FAIL}"
    exit 1
  fi

  title 3 "运行"
  OUT=$(java -cp out com.cloudmall.stage5.Stage5Main 2>&1)
  if printf '%s' "${OUT}" | grep -q "阶段五结束"; then
    ok "Stage5Main 正常跑完"
  else
    bad "Stage5Main 未正常结束"
    printf '%s\n' "${OUT}" | tail -20
  fi

  title 4 "实验行都在"
  local ln
  for ln in "[R0] " "[R1] " "[R2] " "[R3] " "[R4] " "[R5] " "[R6] " "[R7] " "[R8] " "[R9] " "[R10] "; do
    if printf '%s' "${OUT}" | grep -qF "${ln}"; then
      ok "有 ${ln}"
    else
      bad "缺 ${ln}"
    fi
  done

  title 5 "关键数字对不对"
  if printf '%s' "${OUT}" | grep -qF "距上次续约=91s"; then
    ok "R4 剔除发生在 91s（不是 30s/60s）"
  else
    bad "R4 剔除时刻不对 —— 90s 阈值或时间轴被改坏"
  fi
  if printf '%s' "${OUT}" | grep -qF "自我保护=ON"; then
    ok "R5 自我保护触发"
  else
    bad "R5 自我保护没触发（比例判据坏了）"
  fi
  if printf '%s' "${OUT}" | grep -qF "比例=0.50"; then
    ok "R5 心跳比例 0.50 < 0.85"
  else
    bad "R5 心跳比例不对"
  fi
  if printf '%s' "${OUT}" | grep -qF "本应剔除=2"; then
    ok "R5 本应剔除 2 个、实际 0 个"
  else
    bad "R5 没有体现「该剔但没剔」"
  fi
  if printf '%s' "${OUT}" | grep -qF "最坏 120s"; then
    ok "R7 下线到停流量 120s（90+30）"
  else
    bad "R7 缓存尾巴没算出来"
  fi
  if printf '%s' "${OUT}" | grep -qF "0 次新增"; then
    ok "R8 熔断期间下游调用 0 次新增"
  else
    bad "R8 熔断没做到「根本不发」"
  fi
  if printf '%s' "${OUT}" | grep -qF "探针成功->CLOSED"; then
    ok "R9 半开探针成功回 CLOSED"
  else
    bad "R9 半开恢复失败"
  fi
  if printf '%s' "${OUT}" | grep -qF "重新计时"; then
    ok "R10 探针失败回 OPEN 且复位计时"
  else
    bad "R10 计时没复位（会退化成每秒探一次）"
  fi

  title 6 "手册覆盖"
  local kw
  for kw in "注册中心" "续约" "剔除" "自我保护" "租约" "客户端缓存" "熔断" "半开" "探针" "fallback" "雪崩"; do
    if grep -q "${kw}" "docs/stage5-registry-circuitbreaker.md" 2>/dev/null; then
      ok "手册覆盖「${kw}」"
    else
      bad "手册缺「${kw}」"
    fi
  done

  title 7 "验收单与答案"
  local grp
  for grp in "A 组" "B 组" "C 组"; do
    if grep -q "${grp}" "acceptance/stage5-验收.md" 2>/dev/null; then
      ok "验收单含「${grp}」"
    else
      bad "验收单缺「${grp}」"
    fi
  done
  if grep -q "91" "acceptance/stage5-答案.md" 2>/dev/null && grep -q "120" "acceptance/stage5-答案.md" 2>/dev/null; then
    ok "答案含关键数字（91 / 120）"
  else
    bad "答案缺 R4/R7 的关键数字"
  fi
}

# ============================================================
# 阶段六：工程实践（分支 / 门禁 / JVM / 索引 / 分表）
# ============================================================
stage6() {
  printf '\n══════════════════════════════════════════════════════\n'
  printf '\033[1m  阶段六：工程实践（雪花ID / uid%%16 分表 / P3C 门禁 / GC / Git 分支）\033[0m\n'
  printf '══════════════════════════════════════════════════════\n'

  title 1 "交付物"
  need_file "docs/stage6-engineering.md"
  need_file "acceptance/stage6-验收.md"
  need_file "acceptance/stage6-答案.md"
  need_file "src/main/java/com/cloudmall/stage6/SnowflakeId.java"
  need_file "src/main/java/com/cloudmall/stage6/ShardRouter.java"
  need_file "src/main/java/com/cloudmall/stage6/Stage6Main.java"
  need_file "sql/stage6-explain.sql"
  need_file "scripts/git-drill.sh"

  title 2 "编译"
  if ! command -v javac >/dev/null 2>&1; then
    bad "没有 javac，先装 JDK（brew install openjdk@17）"
    printf '\n  \033[31m未通过：%s 项通过，%s 项失败\033[0m\n\n' "${PASS}" "${FAIL}"
    exit 1
  fi
  rm -rf out
  mkdir -p out
  SRC_LIST=$(find src -name '*.java')
  # shellcheck disable=SC2086
  if javac -encoding UTF-8 -d out ${SRC_LIST} 2>/tmp/cloudmall_javac.log; then
    ok "javac 编译通过"
  else
    bad "javac 编译失败"
    tail -5 /tmp/cloudmall_javac.log
    printf '\n  \033[31m未通过：%s 项通过，%s 项失败\033[0m\n\n' "${PASS}" "${FAIL}"
    exit 1
  fi

  title 3 "运行（带 -Xms64m -Xmx64m -XX:+UseG1GC）"
  OUT=$(java -Xms64m -Xmx64m -XX:+UseG1GC -Xlog:gc:file=out/gc-stage6.log -cp out com.cloudmall.stage6.Stage6Main 2>&1)
  if printf '%s' "${OUT}" | grep -q "阶段六结束"; then
    ok "Stage6Main 正常跑完"
  else
    bad "Stage6Main 未正常结束"
    printf '%s\n' "${OUT}" | tail -20
  fi

  title 4 "实验行都在"
  local ln
  for ln in "[X0] " "[X1] " "[X2] " "[X3] " "[X4] " "[X5] " "[X6] " "[X7] " "[X8] " "[X9] "; do
    if printf '%s' "${OUT}" | grep -qF "${ln}"; then
      ok "有 ${ln}"
    else
      bad "缺 ${ln}"
    fi
  done

  title 5 "关键数字对不对"
  if printf '%s' "${OUT}" | grep -qF "seq 最大值=4095"; then
    ok "X2 单毫秒序列用到 4095"
  else
    bad "X2 序列上限不对"
  fi
  if printf '%s' "${OUT}" | grep -qF "重复=0"; then
    ok "X2 4100 个 ID 无重复"
  else
    bad "X2 出现重复 ID"
  fi
  if printf '%s' "${OUT}" | grep -qF "1001->order_09"; then
    ok "X4 uid=1001 路由到 order_09"
  else
    bad "X4 分片路由不对"
  fi
  if printf '%s' "${OUT}" | grep -qF "命中=OK"; then
    ok "X6 基因法反解分片命中"
  else
    bad "X6 基因法失效"
  fi
  if printf '%s' "${OUT}" | grep -qF "6250~6250"; then
    ok "X7 十万 uid 分布均匀"
  else
    bad "X7 分布不均（或样本被改）"
  fi
  if printf '%s' "${OUT}" | grep -qF "命中 5 条"; then
    ok "X8 P3C-lite 五条规则全命中"
  else
    bad "X8 门禁扫描没命中"
  fi

  title 6 "GC 日志"
  if [ -f "out/gc-stage6.log" ]; then
    ok "存在 out/gc-stage6.log"
    if grep -q "Pause Young" "out/gc-stage6.log"; then
      ok "GC 日志含 Pause Young（真实停顿行）"
    else
      bad "GC 日志里没有 Pause Young"
    fi
  else
    bad "缺少 out/gc-stage6.log（java 参数没传对？）"
  fi

  title 7 "Git 分支演练"
  GOUT=$(bash scripts/git-drill.sh 2>&1)
  local g
  for g in "[G1] " "[G2] " "[G3] " "[G4] " "[G5] " "[G6] " "merge-base --is-ancestor"; do
    if printf '%s' "${GOUT}" | grep -qF "${g}"; then
      ok "演练输出含 ${g}"
    else
      bad "演练输出缺 ${g}"
    fi
  done
  if printf '%s' "${GOUT}" | grep -qF "回并后：release/1.0 包含 hotfix"; then
    ok "G6 hotfix 已回并 release"
  else
    bad "G6 回并失败（hotfix 没进 release）"
  fi

  title 8 "SQL 与手册覆盖"
  local kw
  for kw in "分支" "门禁" "GC" "索引" "分表" "雪花" "最左前缀" "选择性" "基因法" "断言"; do
    if grep -q "${kw}" "docs/stage6-engineering.md" 2>/dev/null; then
      ok "手册覆盖「${kw}」"
    else
      bad "手册缺「${kw}」"
    fi
  done
  local sq
  for sq in "EXPLAIN" "cte_max_recursion_depth" "order_15" "selectivity" "pay_amount" "settle - reversed"; do
    if grep -q "${sq}" "sql/stage6-explain.sql" 2>/dev/null; then
      ok "SQL 含「${sq}」"
    else
      bad "SQL 缺「${sq}」"
    fi
  done

  title 9 "验收单与答案"
  local grp
  for grp in "A 组" "B 组" "C 组"; do
    if grep -q "${grp}" "acceptance/stage6-验收.md" 2>/dev/null; then
      ok "验收单含「${grp}」"
    else
      bad "验收单缺「${grp}」"
    fi
  done
  if grep -q "4095" "acceptance/stage6-答案.md" 2>/dev/null && grep -q "6250" "acceptance/stage6-答案.md" 2>/dev/null; then
    ok "答案含关键数字（4095 / 6250）"
  else
    bad "答案缺 X2/X7 的关键数字"
  fi
}

# ============================================================
# 主流程
# ============================================================
TARGET="${1:-stage1}"

case "${TARGET}" in
  stage1)
    stage1
    ;;
  stage2)
    stage2
    ;;
  stage3)
    stage3
    ;;
  stage4)
    stage4
    ;;
  stage5)
    stage5
    ;;
  stage6)
    stage6
    ;;
  all)
    stage1
    stage2
    stage3
    stage4
    stage5
    stage6
    ;;
  *)
    printf '未知参数: %s\n用法: bash scripts/verify.sh [stage1|stage2|stage3|stage4|stage5|stage6|all]\n' "${TARGET}"
    exit 1
    ;;
esac

printf '\n──────────────────────────────────────────────────────\n'
if [ "${FAIL}" -eq 0 ]; then
  printf '  \033[32m通过：%s 项全绿，阶段校验完成\033[0m\n' "${PASS}"
else
  printf '  \033[31m未通过：%s 项通过，%s 项失败\033[0m\n' "${PASS}" "${FAIL}"
fi
printf '──────────────────────────────────────────────────────\n\n'

[ "${FAIL}" -eq 0 ]
