#!/usr/bin/env bash
# 清理 Gitee 上除指定 TAG 以外的全部历史 Release（保留 Git 标签与 GitHub 全量历史）。
#
# 安全不变式：
#   - 只有先确认目标 TAG 的 Release 确实存在于列表里，才删除其他 Release；
#   - 绝不删除 TAG 本身，因此同一版本的 APK / HAP / IPA（错峰上传）会在同一 Release 内累积；
#   - 在上传新版大附件前调用，可先释放老版本附件占用的 Gitee 配额。
set -euo pipefail

KEEP_TAG="${1:?usage: gitee-release-prune.sh <keep-tag>}"
: "${GITEE_TOKEN:?missing GITEE_TOKEN}"
: "${GITEE_OWNER:?missing GITEE_OWNER}"
: "${GITEE_REPO:?missing GITEE_REPO}"

export KEEP_TAG GITEE_TOKEN GITEE_OWNER GITEE_REPO

python3 - <<'PY'
import json
import os
import sys
import urllib.error
import urllib.parse
import urllib.request

OWNER = os.environ["GITEE_OWNER"]
REPO = os.environ["GITEE_REPO"]
KEEP_TAG = os.environ["KEEP_TAG"]
TOKEN = os.environ["GITEE_TOKEN"]
BASE = "https://gitee.com/api/v5/repos/%s/%s" % (OWNER, REPO)


def call(method, path, timeout=60):
    req = urllib.request.Request(
        BASE + path,
        method=method,
        headers={"Accept": "application/json"},
    )
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            return resp.status, resp.read().decode("utf-8", "replace")
    except urllib.error.HTTPError as exc:
        return exc.code, exc.read().decode("utf-8", "replace")
    except Exception as exc:
        return 0, "%s: %s" % (type(exc).__name__, exc)


releases = []
for page in range(1, 10):
    q = urllib.parse.urlencode({"access_token": TOKEN, "per_page": 100, "page": page})
    status, body = call("GET", "/releases?%s" % q)
    if status != 200:
        print("gitee prune skipped: list failed status=%s" % status, file=sys.stderr)
        sys.exit(0)
    batch = json.loads(body)
    if not isinstance(batch, list) or not batch:
        break
    releases.extend(batch)
    if len(batch) < 100:
        break

if not any(isinstance(r, dict) and r.get("tag_name") == KEEP_TAG for r in releases):
    print("gitee prune skipped: keep tag %s not found on Gitee" % KEEP_TAG, file=sys.stderr)
    sys.exit(0)

old = [r for r in releases if isinstance(r, dict) and r.get("tag_name") != KEEP_TAG and r.get("id")]
if not old:
    print("gitee prune: only %s present, nothing to delete" % KEEP_TAG)
    sys.exit(0)

q_del = urllib.parse.urlencode({"access_token": TOKEN})
deleted = 0
for r in old:
    rid = r["id"]
    tag = r.get("tag_name", "")
    status, body = call("DELETE", "/releases/%s?%s" % (rid, q_del))
    if status in (200, 204):
        deleted += 1
        print("gitee prune: deleted old release %s (id=%s)" % (tag, rid))
    else:
        safe_body = (body or "").replace(TOKEN, "***")[:160]
        print("gitee prune: failed to delete %s (id=%s) status=%s %s" % (tag, rid, status, safe_body), file=sys.stderr)

print("gitee prune: deleted %d/%d old release(s), kept %s" % (deleted, len(old), KEEP_TAG))
PY
