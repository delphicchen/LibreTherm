#!/usr/bin/env bash
# 監控微型熱像超分的 Colab 訓練（sr_train/PLAN_MICRO.md）：每 30 秒更新，Ctrl-C 離開。
# 每輪一段：三個大小（m16c8／m16c10／m24c8）各一行（RUN／STOP、iter、每步秒數、剩餘時間、loss、已存的 checkpoint），
# 評估開始後多一行 eval，最後一行是 GPU。資料來自本機 orchestrate.sh 的 status.log，不另外呼叫 colab。
F=${OUT:-$HOME/.cache/mv_work/micro}/status.log
watch -n 30 "tail -n 24 '$F'"
