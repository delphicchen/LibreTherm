#!/usr/bin/env bash
# v8 progress (sr_train/PLAN_V8.md): the orchestrator's status log, newest last.
tail -n ${1:-25} "${OUT:-$HOME/.cache/mv_work/v8h}/status.log"
