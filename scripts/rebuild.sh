#!/usr/bin/env bash
set -euo pipefail
source "$(dirname "$0")/env.sh"
KB_BUILD=1 scripts/start.sh --dual
