#!/bin/bash
# Nightly release of «همراهِ طیف» (user 1405/09/06): once a day at 02:00 Tehran, after the day's bug fixes are in,
# ship a new version — but only when app code changed since the last release tag (rel-<versionCode>).
#   1 bump versionCode/patch → 2 build → 3 clean + Hamsohbat-sign → 4 release gate (VirusTotal 0 + Play Protect appeal)
#   → 5 publish to tizbin (in-app updater + tizbin.org/hamrah) → 6 answer the tickets marked «fixed»
#   → 7 push «نسخهٔ تازه» to every user → 8 report to the admin's Bale chat.
# Any failure before step 5 publishes nothing and is reported to Bale.
set -uo pipefail
exec 9>/tmp/hamrah-nightly.lock; flock -n 9 || exit 0
cd /home/rasta/repo-dash
LOG=/home/rasta/crm-ops/android-release/hamrah-nightly.log
exec >>"$LOG" 2>&1
echo "=== $(date -u +%F' '%T) UTC"
. /root/.rastafin-secrets/hamrah-bale.env
bale() { curl -s -m 20 -H "Content-Type: application/json" -d "$(python3 -c 'import json,sys;print(json.dumps({"chat_id":"1149406623","text":sys.argv[1]}))' "$1")" \
         "https://tapi.bale.ai/bot$BALE_TOKEN/sendMessage" >/dev/null; }
fail() { echo "FAIL: $1"; bale "⚠️ انتشارِ شبانهٔ همراهِ طیف انجام نشد: $1"; exit 1; }

LAST=$(git tag -l 'rel-*' | sort -t- -k2 -n | tail -1)
[ -n "$LAST" ] || fail "no release tag"
if git diff --quiet "$LAST" HEAD -- app/; then echo "no app changes since $LAST"; exit 0; fi

VC=$(grep -oP 'versionCode = \K[0-9]+' app/build.gradle.kts); VN=$(grep -oP 'versionName = "\K[^"]+' app/build.gradle.kts)
NVC=$((VC + 1)); NVN=$(python3 -c "v='$VN'.split('.');v+=['0']*(3-len(v));v[2]=str(int(v[2])+1);print('.'.join(v[:3]))")
sed -i "s/versionCode = $VC /versionCode = $NVC /; s/versionName = \"$VN\"/versionName = \"$NVN\"/" app/build.gradle.kts
grep -q "versionCode = $NVC " app/build.gradle.kts || fail "version bump"
CHANGES=$(git log --format='- %s' "$LAST"..HEAD -- app/ | head -12)
git commit -qam "release $NVN ($NVC)" || fail "commit"

export JAVA_TOOL_OPTIONS=-Djava.net.preferIPv6Addresses=true ANDROID_HOME=/opt/android-sdk
timeout 2400 /opt/gradle/gradle-8.9/bin/gradle --no-daemon -q :app:assembleRelease || fail "build"
OUT=/home/rasta/crm-ops/android-release/out; mkdir -p $OUT
APK=$OUT/hamrah-$NVN-$NVC.apk
tools/clean-apk.sh app/build/outputs/apk/release/app-release.apk "$APK" || fail "clean-apk"
/root/keys/sign-app.sh "$APK" || fail "sign"

G=$(/home/rasta/crm-ops/android-release/release-gate.sh "$APK" com.rasta.hamrah \
  "Hamrah-e Teyf (com.rasta.hamrah) is a support app for families of children with autism: articles, a moderated community forum, expert Q&A, support tickets, chat with specialists (text, images, documents, voice notes) and in-app voice calls placed by verified specialists, plus picture-based communication tools (AAC) for the child.")
echo "$G"
case "$G" in "GATE OK"*) ;; *) fail "$G";; esac

tools/publish-apk.sh "$APK" "نسخهٔ $NVN: رفعِ اشکال‌ها و بهبودها." --publish || fail "publish"
MB=$(python3 -c "import os;print(round(os.path.getsize('$APK')/1048576))")
ssh tizbin python3 - "$NVN" "$MB" <<'PY'
import re, sys
A = [a.translate(str.maketrans("0123456789.", "۰۱۲۳۴۵۶۷۸۹٫")) for a in sys.argv[1:]]
p = "/var/www/tizbin/hamrah/index.html"; s = open(p, encoding="utf-8").read()
s = re.sub(r'<span class="pill">نسخهٔ [^<]*</span>', '<span class="pill">نسخهٔ %s</span>' % A[0], s)
s = re.sub(r'<span class="pill">[۰-۹]+ مگابایت</span>', '<span class="pill">%s مگابایت</span>' % A[1], s)
if "<html" in s and len(s) > 2000:            # never truncate the live page on a bad edit
    open(p + ".tmp", "w", encoding="utf-8").write(s)
    import os; os.replace(p + ".tmp", p)
PY
git tag -f "rel-$NVC" >/dev/null

# tickets whose bug was fixed in code → «fixed in version X, please update»
N=$(ssh tizbin bash -s -- "$NVN" <<'R'
set -a; . /home/rasta/raha-support/.env; set +a
B=http://127.0.0.1:8280; H="X-Admin-Key: $SUPPORT_ADMIN_KEY"
curl -s -H "$H" "$B/admin/tickets?status=review,open" | python3 -c '
import json,sys,subprocess,os
v=sys.argv[1].translate(str.maketrans("0123456789","۰۱۲۳۴۵۶۷۸۹"))
n=0
for t in json.load(sys.stdin)["items"]:
    if t.get("app")!="hamrah" or t.get("flag")!="fixed": continue
    body=f"مشکلی که گزارش کرده بودید برطرف شد و در نسخهٔ {v} همراهِ طیف درست شده است. لطفاً برنامه را به‌روزرسانی کنید (از اعلانِ به‌روزرسانی در خودِ برنامه یا tizbin.org/hamrah). اگر باز هم مشکلی دیدید، همین‌جا بنویسید."
    d=json.dumps({"status":"answered","body":body,"flag":""},ensure_ascii=False)
    subprocess.run(["curl","-s","-o","/dev/null","-H","X-Admin-Key: "+os.environ["SUPPORT_ADMIN_KEY"],"-H","Content-Type: application/json","-d",d,
                    "http://127.0.0.1:8280/admin/tickets/%s/answer" % t["no"]])
    n+=1
print(n)' "$1"
R
)

# push «new version» to everyone (inbox + FCM)
ssh tizbin "cd /home/rasta/hamrah && python3 - '$NVN'" <<'PY'
import importlib.util, sys, time
v = sys.argv[1].translate(str.maketrans("0123456789", "۰۱۲۳۴۵۶۷۸۹"))
spec = importlib.util.spec_from_file_location("hapi", "/home/rasta/hamrah/hamrah-api.py")
m = importlib.util.module_from_spec(spec); sys.argv = ["x"]; spec.loader.exec_module(m)
store = m.Store()
for u in store.all("users"):
    if u.get("status") in ("DELETED", "BLOCKED"):
        continue
    m.add_notification(store, u["id"], "SAFETY_NOTICE", "نسخهٔ تازهٔ همراهِ طیف",
                       f"نسخهٔ {v} آماده است؛ برای به‌روزرسانی بزنید یا از tizbin.org/hamrah دریافت کنید.", force=True)
time.sleep(10)
PY
bale "✅ همراهِ طیف $NVN منتشر شد (ویروس‌توتال: ${G#*vt=}، درخواستِ پلی‌پروتکت ثبت شد). $N تیکت پاسخِ «رفع شد» گرفت.
$CHANGES"
echo "released $NVN ($NVC), tickets answered: $N"
