#!/usr/bin/env sh
set -eu
APP_HOME="$(cd "$(dirname "$0")" && pwd)"
exec gradle -p "$APP_HOME" "$@"
