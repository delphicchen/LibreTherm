#!/usr/bin/env bash
# Training progress, refreshed every 60 s (Ctrl+C stops only the view).
while :; do clear; tail -n 24 "${OUT:-$HOME/.cache/mv_work/quant2}/status.log"; sleep 60; done
