#!/usr/bin/env bash
# v9 progress, newest last; run it on the computer that started the training (launch_v9.sh)
tail -n ${1:-30} "${OUT:-$HOME/v9x4}/status.log"
