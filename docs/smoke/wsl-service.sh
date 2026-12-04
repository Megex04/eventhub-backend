#!/usr/bin/env bash
# Runs inside WSL (Ubuntu). Windows has no SIGTERM, so the shutdown step of the smoke runs the jar
# under a Linux JVM (a JRE 21 in ~/eventhub-jre) and stops it with a real SIGTERM. The services of
# Windows and WSL share localhost, so Keycloak, PostgreSQL and RabbitMQ are reached as usual.
#
#   wsl-service.sh start <jar> <log>      starts the jar, writes <log>.pid
#   wsl-service.sh term  <log> <seconds>  sends SIGTERM and says how long the process took to exit
#   wsl-service.sh kill  <log>            hard stop of the process it started (cleanup only)
set -u
case "$1" in
  start)
    export POSTGRES_PASSWORD="${POSTGRES_PASSWORD:-eventhub_dev}" RABBITMQ_DEFAULT_PASS="${RABBITMQ_DEFAULT_PASS:-eventhub_dev}"
    # Detached from the WSL session (a plain background job did not survive the end of the wsl.exe
    # call that started it). The inner shell writes its own PID and then becomes the JVM (exec), so
    # the PID in the file is the java process and SIGTERM reaches it directly.
    setsid -f bash -c 'echo $$ >"$1.pid"; exec "$HOME/eventhub-jre/bin/java" -jar "$2" --spring.profiles.active=local >"$1" 2>&1 </dev/null' _ "$3" "$2"
    ;;
  term)
    pid="$(cat "$2.pid")"
    start=$(date +%s%N)
    kill -TERM "$pid" || { echo "ERROR kill"; exit 2; }
    limit=$(( $3 * 1000 ))
    while kill -0 "$pid" 2>/dev/null; do
      elapsed=$(( ($(date +%s%N) - start) / 1000000 ))
      if [ "$elapsed" -ge "$limit" ]; then echo "STILL_RUNNING after ms=$elapsed"; exit 1; fi
      sleep 0.1
    done
    echo "EXITED ms=$(( ($(date +%s%N) - start) / 1000000 ))"
    ;;
  kill)
    # Cleanup of a failed run: only the process this script started.
    pid="$(cat "$2.pid" 2>/dev/null)"
    [ -n "$pid" ] && kill -KILL "$pid" 2>/dev/null
    ;;
esac
