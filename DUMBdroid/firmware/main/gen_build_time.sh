#!/bin/bash
echo "#define BUILD_EPOCH_SEC $(date +%s)LL" > "$1"
