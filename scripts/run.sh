#!/usr/bin/env bash
# ============================================================
# cloudmall-be 一键运行
#   用法： bash scripts/run.sh [stage1|stage2|stage3|stage4|stage5|stage6|all]
# 兼容 macOS 自带 bash 3.2：不用关联数组、不用 mapfile、不用 ${var,,}
# ============================================================
set -u

ROOT=$(cd "$(dirname "$0")/.." && pwd)
cd "${ROOT}" || exit 1

if ! command -v javac >/dev/null 2>&1; then
  printf '\033[31m没找到 javac\033[0m\n'
  printf '先装 JDK 17（Mac，一次性，免费）：\n'
  printf '  brew install openjdk@17\n'
  printf '  echo "export JAVA_HOME=/opt/homebrew/opt/openjdk@17" >> ~/.zshrc\n'
  printf '  echo "export PATH=\\$JAVA_HOME/bin:\\$PATH" >> ~/.zshrc\n'
  printf '  source ~/.zshrc && javac -version\n'
  exit 1
fi

printf '\033[36mjavac: %s\033[0m\n' "$(javac -version 2>&1)"
rm -rf out
mkdir -p out

SRC_LIST=$(find src -name '*.java')
# shellcheck disable=SC2086
javac -encoding UTF-8 -d out ${SRC_LIST} || { printf '\033[31m编译失败\033[0m\n'; exit 1; }

TARGET="${1:-stage1}"

case "${TARGET}" in
  stage1)
    java -cp out com.cloudmall.stage1.Main
    ;;
  stage2)
    java -cp out com.cloudmall.stage2.Stage2Main
    ;;
  stage3)
    java -cp out com.cloudmall.stage3.Stage3Main
    ;;
  stage4)
    java -cp out com.cloudmall.stage4.Stage4Main
    ;;
  stage5)
    java -cp out com.cloudmall.stage5.Stage5Main
    ;;
  stage6)
    java -Xms64m -Xmx64m -XX:+UseG1GC -Xlog:gc:file=out/gc-stage6.log -cp out com.cloudmall.stage6.Stage6Main
    ;;
  all)
    java -cp out com.cloudmall.stage1.Main
    printf '\n'
    java -cp out com.cloudmall.stage2.Stage2Main
    printf '\n'
    java -cp out com.cloudmall.stage3.Stage3Main
    printf '\n'
    java -cp out com.cloudmall.stage4.Stage4Main
    printf '\n'
    java -cp out com.cloudmall.stage5.Stage5Main
    printf '\n'
    java -Xms64m -Xmx64m -XX:+UseG1GC -Xlog:gc:file=out/gc-stage6.log -cp out com.cloudmall.stage6.Stage6Main
    ;;
  *)
    printf '未知参数: %s\n用法: bash scripts/run.sh [stage1|stage2|stage3|stage4|stage5|stage6|all]\n' "${TARGET}"
    exit 1
    ;;
esac
