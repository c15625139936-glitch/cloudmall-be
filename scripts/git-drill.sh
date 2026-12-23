#!/usr/bin/env bash
# ============================================================
# 阶段六 · Git 分支演练（在 .tmp/git-drill 里做一个独立仓库，不碰主仓库）
#
# 用法： bash scripts/git-drill.sh
#
# 兼容 macOS bash 3.2：不用关联数组 / mapfile / ${var,,} / &>> / wait -n
# ============================================================
set -u

ROOT=$(cd "$(dirname "$0")/.." && pwd)
DIR="${ROOT}/.tmp/git-drill"

rm -rf "${DIR}"
mkdir -p "${DIR}"
cd "${DIR}" || exit 1

git init -q -b main 2>/dev/null || git init -q
git config user.name "drill"
git config user.email "drill@cloudmall.local"
git config commit.gpgsign false

printf 'cloudmall drill\n' > README.md
git add -A
git commit -qm "init: 仓库初始化"

# ---------- G1 feature 分支 ----------
git checkout -q -b feature/order-idem
printf 'idem-key: userId+api+key\n' >> app.txt
git add -A
git commit -qm "feat(order): 幂等键三元组"
printf 'replay: channelTxnId first\n' >> app.txt
git add -A
git commit -qm "feat(order): 回调重放防护"
G1=$(git rev-list --count HEAD)
printf '[G1] feature/order-idem 上 %s 个提交（含 init），分支名带业务语义=order-idem ← 不用 dev1/dev2 这种名字\n' "${G1}"

# ---------- G2 merge --no-ff ----------
git checkout -q main
git merge -q --no-ff feature/order-idem -m "merge: feature/order-idem -> main"
G2=$(git rev-list --count HEAD)
printf '[G2] merge --no-ff 后 main 共 %s 个提交，保留 merge commit ← 快进合并会抹掉「这批改动是一起的」这个事实\n' "${G2}"

# ---------- G3 release 分支 ----------
git checkout -q -b release/1.0
printf '1.0\n' > VERSION
git add -A
git commit -qm "chore(release): 版本 1.0.0"
G3=$(git branch --list 'release/*' | wc -l | tr -d ' ')
printf '[G3] release/1.0 从 main 切出并单独提版本号（release 分支只允许改版本/配置，不允许加功能），release 分支数=%s\n' "${G3}"

# ---------- G4 hotfix 从 main 切出 ----------
git checkout -q main
git checkout -q -b hotfix/stock-negative
printf 'fix: stock >= 0 check\n' >> app.txt
git add -A
git commit -qm "fix(stock): 扣减前校验非负"
G4=$(git rev-list --count hotfix/stock-negative)
printf '[G4] hotfix 必须从 main（线上代码）切出，不能从 release 或 feature 切。hotfix 分支提交数=%s\n' "${G4}"

git checkout -q main
git merge -q --no-ff hotfix/stock-negative -m "merge: hotfix -> main"
git tag v1.0.1

# ---------- G5 回并前检查 ----------
if git merge-base --is-ancestor hotfix/stock-negative release/1.0; then
  G5="包含"
else
  G5="不包含"
fi
printf '[G5] 回并前：release/1.0 %s hotfix ← 这是线上最常见的漏洞：hotfix 只合了 main，忘了回并 release\n' "${G5}"

# ---------- G6 回并 + 校验 ----------
git checkout -q release/1.0
git merge -q --no-ff hotfix/stock-negative -m "merge: hotfix 回并 release/1.0"
if git merge-base --is-ancestor hotfix/stock-negative release/1.0; then
  G6="包含"
else
  G6="不包含"
fi
printf '[G6] 回并后：release/1.0 %s hotfix（merge-base --is-ancestor 校验）← 不回并的话，下个版本把 bug 原样发出去\n' "${G6}"

git checkout -q main

printf '\n---------- 分支图（贴到验收单 C1）----------\n'
git log --graph --oneline --all --decorate
printf '\n---------- 分支与标签 ----------\n'
git branch -a
git tag
printf '=== Git 演练结束（目录 .tmp/git-drill，uncommitted 不影响主仓库）===\n'
