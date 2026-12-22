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
# 主流程
# ============================================================
TARGET="${1:-stage1}"

case "${TARGET}" in
  stage1)
    stage1
    ;;
  all)
    stage1
    ;;
  *)
    printf '未知参数: %s\n用法: bash scripts/verify.sh [stage1|all]\n' "${TARGET}"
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
