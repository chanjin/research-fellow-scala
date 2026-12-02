#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
DIST_DIR="${1:-$ROOT_DIR/dist}"

echo "[1/3] Building Fat JAR via sbt server/assembly..."
(cd "$ROOT_DIR" && sbt "server/assembly")

JAR_SRC="$ROOT_DIR/modules/server/target/scala-3.9.0/research-fellow.jar"
if [[ ! -f "$JAR_SRC" ]]; then
  echo "Error: Fat JAR not found at $JAR_SRC" >&2
  exit 1
fi

echo "[2/3] Assembling deployment bundle at $DIST_DIR ..."
mkdir -p "$DIST_DIR/data/pdfs" "$DIST_DIR/data/extracted_documents"
cp "$JAR_SRC" "$DIST_DIR/research-fellow.jar"
rm -rf "$DIST_DIR/specs" "$DIST_DIR/prompts"
cp -R "$ROOT_DIR/specs" "$DIST_DIR/specs"
cp -R "$ROOT_DIR/prompts" "$DIST_DIR/prompts"

cat > "$DIST_DIR/run.sh" <<'EOF'
#!/usr/bin/env bash
set -euo pipefail
APP_DIR="$(cd "$(dirname "$0")" && pwd)"
PORT="${PORT:-8080}"
HOST="${HOST:-127.0.0.1}"
DATA_DIR="${RESEARCH_FELLOW_DATA:-$APP_DIR/data}"

exec java -Xms256m -Xmx1g \
  -jar "$APP_DIR/research-fellow.jar" \
  --root "$APP_DIR" \
  --data "$DATA_DIR" \
  --host "$HOST" \
  --port "$PORT"
EOF
chmod +x "$DIST_DIR/run.sh"

echo "[3/3] Done! Start deployed server with:"
echo "  $DIST_DIR/run.sh"
