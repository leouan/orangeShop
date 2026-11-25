#!/usr/bin/env sh
set -eu
cd "$(dirname "$0")"

if [ "$(uname -s)" = Darwin ] && /usr/libexec/java_home -v 17 >/dev/null 2>&1; then
    export JAVA_HOME="$(/usr/libexec/java_home -v 17)"
fi

exec mvn -ntp spring-boot:run -Dspring-boot.run.profiles=demo
