#!/usr/bin/env bash
# 解析或创建同名 Gitee Release，成功时只把 release id 打到 stdout。
#
# 设计要点（对应 run 47971133340 的误判）：
#   - GET /releases/tags/{tag} 只有 404（或 200 + null）才创建，绝不「非 200 就建」；
#   - GET 返回 400 或其他非 200 时，先翻 GET /releases 列表按 tag_name 查找；
#   - POST /releases 返回 400（tag 已存在）时同样走列表兜底；
#   - 502 / 503 / 504 与网络错误按 attempt*5s 避退重试，最多 3 轮；
#   - 最终拿不到 id 才 exit 1，并把 Gitee 返回体前 200 字符打出来便于定位。
set -euo pipefail

TAG="${1:?usage: gitee-release-resolve.sh <tag>}"
: "${GITEE_TOKEN:?missing GITEE_TOKEN}"
: "${GITEE_OWNER:?missing GITEE_OWNER}"
: "${GITEE_REPO:?missing GITEE_REPO}"

export TAG GITEE_TOKEN GITEE_OWNER GITEE_REPO
export TARGET_COMMITISH="${TARGET_COMMITISH:-}"
export CREATE_RELEASE="${CREATE_RELEASE:-true}"
export RELEASE_BODY="${RELEASE_BODY:-}"

python3 - <<'PY'
import json
import os
import sys
import time
import urllib.error
import urllib.parse
import urllib.request

OWNER = os.environ["GITEE_OWNER"]
REPO = os.environ["GITEE_REPO"]
TAG = os.environ["TAG"]
TOKEN = os.environ["GITEE_TOKEN"]
COMMITISH = os.environ.get("TARGET_COMMITISH", "")
CREATE = os.environ.get("CREATE_RELEASE", "true").strip().lower() in ("1", "true", "yes")
BODY = os.environ.get("RELEASE_BODY", "").strip() or "Release %s" % TAG

BASE = "https://gitee.com/api/v5/repos/%s/%s" % (OWNER, REPO)
TRANSIENT = {0, 429, 500, 502, 503, 504}


def log(message):
    print(message, file=sys.stderr, flush=True)


def query(extra=None):
    params = {"access_token": TOKEN}
    if extra:
        params.update(extra)
    return urllib.parse.urlencode(params)


def call(method, path, payload=None, timeout=60):
    data = payload.encode("utf-8") if isinstance(payload, str) else payload
    req = urllib.request.Request(
        BASE + path,
        data=data,
        method=method,
        headers={
            "Accept": "application/json",
            "Content-Type": "application/json;charset=UTF-8",
        },
    )
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            return resp.status, resp.read().decode("utf-8", "replace")
    except urllib.error.HTTPError as exc:
        try:
            return exc.code, exc.read().decode("utf-8", "replace")
        except Exception:
            return exc.code, ""
    except Exception as exc:  # 网络错误统一记为 status=0
        return 0, "%s: %s" % (type(exc).__name__, exc)


def extract_id(body):
    try:
        data = json.loads(body)
    except Exception:
        return ""
    if isinstance(data, dict):
        value = data.get("id")
        return str(value) if value not in (None, "") else ""
    return ""


def body_head(body):
    text = (body or "").replace(TOKEN, "***").replace("\n", " ").strip()
    return text[:200]


def lookup_tag():
    path = "/releases/tags/%s?%s" % (urllib.parse.quote(TAG, safe=""), query())
    return call("GET", path)


def lookup_list():
    last = (0, "")
    for page in range(1, 6):
        status, body = call("GET", "/releases?%s" % query({"per_page": 100, "page": page}))
        last = (status, body)
        if status != 200:
            return "", last
        try:
            releases = json.loads(body)
        except Exception:
            return "", last
        if not isinstance(releases, list) or not releases:
            return "", last
        for release in releases:
            if not isinstance(release, dict):
                continue
            if release.get("tag_name") == TAG and release.get("id") not in (None, ""):
                return str(release["id"]), last
        if len(releases) < 100:
            return "", last
    return "", last


def create_release():
    payload = json.dumps(
        {"tag_name": TAG, "name": TAG, "body": BODY, "target_commitish": COMMITISH},
        ensure_ascii=False,
    )
    return call("POST", "/releases?%s" % query(), payload, timeout=120)


def wait(attempt):
    time.sleep(min(attempt * 5, 30))


def create_with_fallback(attempt):
    status, body = create_release()
    log("release create status=%s (attempt %d/3)" % (status, attempt))
    found = extract_id(body)
    if found:
        return found, (status, body)
    if status not in TRANSIENT:
        log("release create response: %s" % (body_head(body) or "<empty>"))
    if status not in TRANSIENT:
        # 400 常见于「同名 release 已存在」，无论提示文案如何都先翻列表。
        found, last = lookup_list()
        if found:
            log("release found via list fallback after create")
            return found, last
        return "", last
    wait(attempt)
    return "", (status, body)


def main():
    last_status, last_body = 0, ""
    for attempt in range(1, 4):
        status, body = lookup_tag()
        last_status, last_body = status, body
        log("release lookup status=%s (attempt %d/3)" % (status, attempt))

        if status == 200:
            found = extract_id(body)
            if found:
                print(found)
                return 0
            # Gitee 对尚未创建的 tag 有时返回 200 + null，按未创建处理。
            if not CREATE:
                log("release %s not found (no-create mode)" % TAG)
                return 0
            # Gitee 的 tags 端点偶尔返回 200 + 空数组/null；先翻列表再创建，
            # 避免对已存在的 release 重复 POST（400 后只能再翻一次列表）。
            found, last = lookup_list()
            if found:
                print(found)
                return 0
            found, last = create_with_fallback(attempt)
            last_status, last_body = last
            if found:
                print(found)
                return 0
            continue

        if status == 404:
            if not CREATE:
                log("release %s not found (no-create mode)" % TAG)
                return 0
            found, last = lookup_list()
            if found:
                print(found)
                return 0
            found, last = create_with_fallback(attempt)
            last_status, last_body = last
            if found:
                print(found)
                return 0
            continue

        if status in TRANSIENT:
            wait(attempt)
            continue

        # 400 或其他非 200：先按 tag_name 翻列表，绝不盲目创建。
        found, last = lookup_list()
        last_status, last_body = last
        if found:
            print(found)
            return 0
        if last_status in TRANSIENT:
            wait(attempt)
        else:
            wait(attempt)

    log("::error::无法解析或创建 Gitee Release %s (last status=%s)" % (TAG, last_status))
    log("Gitee response: %s" % (body_head(last_body) or "<empty>"))
    return 1


sys.exit(main())
PY
