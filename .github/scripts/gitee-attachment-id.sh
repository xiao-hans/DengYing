#!/usr/bin/env bash
# 读取 Gitee Release 附件列表，打印匹配附件的 id。
#
# 用法：gitee-attachment-id.sh <release_id> <name> [size]
#   - 只给 name：匹配同名附件（用于识别待替换的旧附件）
#   - 同时给 size：匹配「文件名 + 字节数」（用于确认上传是否真正落地）
#
# 退出码：0=列表读取成功（stdout 可能为空）；2=连续 3 次读取列表失败。
# Gitee 的 attach_files 列表在刚上传后可能有短暂一致性窗口，因此内部带重试。
set -euo pipefail

RELEASE_ID="${1:?usage: gitee-attachment-id.sh <release_id> <name> [size]}"
NAME="${2:?missing attachment name}"
SIZE="${3:-}"
: "${GITEE_TOKEN:?missing GITEE_TOKEN}"
: "${GITEE_OWNER:?missing GITEE_OWNER}"
: "${GITEE_REPO:?missing GITEE_REPO}"

BASE="https://gitee.com/api/v5/repos/$GITEE_OWNER/$GITEE_REPO"
TMP=$(mktemp)
trap 'rm -f "$TMP"' EXIT

for attempt in 1 2 3; do
  if curl -fSs --connect-timeout 15 --max-time 60 \
    "$BASE/releases/$RELEASE_ID/attach_files?access_token=$GITEE_TOKEN&per_page=100" \
    -o "$TMP"; then
    python3 - "$TMP" "$NAME" "$SIZE" <<'PY'
import json
import sys

path, name, size = sys.argv[1], sys.argv[2], sys.argv[3]
try:
    with open(path, encoding="utf-8") as fh:
        data = json.load(fh)
except Exception:
    data = []
wanted = int(size) if size else None
for item in data if isinstance(data, list) else []:
    if not isinstance(item, dict) or item.get("name") != name:
        continue
    if wanted is not None and int(item.get("size") or 0) != wanted:
        continue
    attachment_id = item.get("id")
    if attachment_id not in (None, ""):
        print(attachment_id)
    break
PY
    exit 0
  fi
  sleep $((attempt * 2))
done

echo "gitee attachment list unavailable after 3 attempts" >&2
exit 2
