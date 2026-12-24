#!/usr/bin/env python3
"""Look at the two repository secrets before a build, and say only yes or no about them: never a value or a part of one.

GOOGLE_CLIENT holds the app's Client ID and Client secret at Google, in any order. A build with only one of them would
offer a sign-in that fails on the phone, so it stops here. With a folder given, the pair is written to google.txt there.
"""
import json
import os
import re
import sys
import urllib.error
import urllib.parse
import urllib.request


def say(what, ok):
    print("%-58s %s" % (what, "yes" if ok else "NO"), flush=True)
    return ok


class Still(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *args):
        return None


def known(client, secret):
    """Asks Google about a sign-in that cannot be: a wrong pair is refused as a client, a right one only for the made-up ticket."""
    form = urllib.parse.urlencode({"client_id": client, "client_secret": secret, "refresh_token": "none", "grant_type": "refresh_token"}).encode()
    try:
        urllib.request.urlopen("https://oauth2.googleapis.com/token", form, timeout=30)
        return "ok"
    except urllib.error.HTTPError as e:
        try:
            word = json.loads(e.read()).get("error", "")
        except ValueError:
            word = ""
        return word if re.fullmatch("[a-z_]{1,40}", word) else "unclear"
    except OSError:
        return "no answer"


def page_opens(client):
    query = urllib.parse.urlencode({"client_id": client, "redirect_uri": "http://127.0.0.1:49152", "response_type": "code",
                                    "scope": "https://www.googleapis.com/auth/drive.file", "state": "check"})
    try:
        urllib.request.build_opener(Still).open("https://accounts.google.com/o/oauth2/v2/auth?" + query, timeout=30)
        return True
    except urllib.error.HTTPError as e:
        return e.code in (302, 303) and "/error" not in urllib.parse.urlparse(e.headers.get("Location", "")).path
    except OSError:
        return None


def main():
    good = True
    text = os.environ.get("GOOGLE_CLIENT", "")
    if not text:
        print("no GOOGLE_CLIENT: this build has no sign-in")
    else:
        ids = set(re.findall(r"\d+-[a-z0-9]+\.apps\.googleusercontent\.com", text))
        # Without a space between them the ID's digits would be taken for the end of the secret.
        secrets = set(re.findall(r"GOCSPX-[A-Za-z0-9_-]+", re.sub(r"\d{6,}-[a-z0-9]{32}\.apps\.googleusercontent\.com", " ", text)))
        good &= say("GOOGLE_CLIENT has the Client ID", len(ids) == 1)
        good &= say("GOOGLE_CLIENT has the Client secret", len(secrets) == 1)
        if good:
            client, secret = ids.pop(), secrets.pop()
            answer = known(client, secret)
            if answer in ("no answer", "unclear"):
                print("Google gave no clear answer about the pair")
            else:
                good &= say("Google knows this pair (%s)" % answer, answer != "invalid_client")
            opens = page_opens(client)
            print("the sign-in page opens for it: %s" % {True: "yes", False: "NO", None: "no answer"}[opens])
            if good and len(sys.argv) > 1:
                with open(os.path.join(sys.argv[1], "google.txt"), "w") as f:
                    f.write(client + " " + secret)
    if "SIGN_SECRET" in os.environ:
        key = os.environ["SIGN_SECRET"].strip()
        if not key:
            print("no SIGN_SECRET: the test key stays")
        else:
            good &= say("SIGN_SECRET is long and varied enough", len(key) >= 30 and len(set(key)) >= 12)
    sys.exit(0 if good else "::error::A repository secret is not whole, see the line with NO")


if __name__ == "__main__":
    main()
