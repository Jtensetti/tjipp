"""Render public Swedish store pages from the same notice served by /native/notice."""
import argparse
import base64
from html import escape
import json
from pathlib import Path
import sys

import transport

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "verification"))
from enrollment_policy import read_policy

TITLES = {"support": "Hjälp med Tjipp", "integritet": "Integritetspolicy",
          "villkor": "Användarvillkor", "radering": "Begär radering"}
STYLE = """
*{box-sizing:border-box}
body{margin:0;background:#faf8f2;color:#10343b;font:1.1rem/1.6 system-ui,sans-serif;overflow-wrap:anywhere}
header{background:#10343b;color:#f8f9eb}
header div,main,footer{max-width:44rem;margin:auto;padding:1.2rem clamp(1.15rem,4vw,2rem)}
strong{font-size:1.8rem;letter-spacing:-.05em}
nav{display:flex;flex-wrap:wrap;gap:.45rem 1.2rem;padding:.45rem 0}
a{color:inherit;text-underline-offset:.2em}
a:focus-visible{outline:3px solid currentColor;outline-offset:3px}
[aria-current]{color:#bbf0cc;text-decoration-thickness:3px}
h1,h2{line-height:1.16;letter-spacing:-.03em}
h1{font-size:clamp(2rem,6vw,3rem)}
h2{font-size:1.36rem;margin:2rem 0 .45rem}
p{margin:.5rem 0 1rem;white-space:pre-wrap}
footer{border-top:1px solid #d7dbd3;margin-top:1rem}
footer h2{margin-top:0}
@media(prefers-color-scheme:dark){body{background:#141716;color:#f5f4eb}}
@media print{body,header{background:white;color:black}nav{display:none}}
"""


def render(policy):
    public = policy.public()
    notice = json.loads(base64.b64decode(public["noticeJSON"], validate=True))
    def paragraph(field):
        return f'<p>{escape(notice[field])}</p>'
    bodies = {
        "integritet": (paragraph("privacy") + "<h2>Så jämförs dina bilder</h2>" +
                       paragraph("biometrics") + "<h2>Om du ångrar dig</h2>" +
                       paragraph("withdrawal") +
                       '<p><a href="radering.html">Begär att uppgifter raderas</a></p>'),
        "villkor": paragraph("terms"),
        "radering": """<p>Kontakta oss via uppgifterna nedan och skriv att du vill radera ditt ID och
tillhörande uppgifter i Tjipp. Du kan också be om att få en viss uppgift raderad.</p>
<p>Skicka inga id-handlingar, bilder, personnummer eller koder med e-post.
Be om instruktioner för hur du kan bekräfta vem du är.</p>
<h2>Vad händer med mitt ID?</h2>
<p>Om du vill stoppa användningen direkt väljer du Inställningar → Spärra mitt ID.
Kontrollera att spärren har bekräftats. En spärr är permanent.
Att avinstallera appen varken spärrar ditt ID eller raderar uppgifterna på servern.</p>
<p>Läs om lagring och radering i <a href="integritet.html">integritetspolicyn</a>.</p>""",
        "support": f"""<h2>Har du förlorat telefonen?</h2>
<p>Använd din sparade spärrkod på <a href="{escape(transport.URL)}">spärrsidan</a>.
Kontrollera att du får en bekräftelse. Kontakta oss direkt om du saknar koden eller bekräftelsen.</p>
<p>Har du kvar telefonen kan du välja Inställningar → Spärra mitt ID.
Spärren är permanent. För att använda Tjipp på en ny telefon behöver du registrera dig på nytt.</p>
<h2>Hur registrerar jag mig?</h2>
<p>Använd ett giltigt svenskt pass eller nationellt id-kort från Polisen.
Skanna fotosidan i passet eller baksidan av id-kortet. Du kan också skriva in uppgifterna.
Håll telefonen stilla mot handlingen under varje chipläsning.</p>
<p>Du tar tre bilder i båda fallen. Välj ”Fortsätt utan automatisk ansiktsanalys”
om du vill att en handläggare ska jämföra bilderna med fotot i chipet.</p>
<p>På Android behöver du också använda telefonens egen biometri för att låsa upp
säkerhetsnyckeln. Det gäller även om du väljer en handläggare för bildjämförelsen.</p>
<h2>Varför fungerar inte QR-koden?</h2>
<p>Starta själv ärendet hos tjänsten. Öppna Legitimera och välj Skanna QR-kod.
Om koden har gått ut startar du om ärendet hos tjänsten. Kontrollera mottagaren
och jämför koderna på båda skärmarna innan du godkänner.</p>
<h2>Hur länge gäller mitt ID?</h2>
<p>Du ser datumet i Mitt ID. Ditt ID gäller som längst till och med id-handlingens sista giltighetsdag.</p>
<p><a href="radering.html">Så begär du radering av dina uppgifter</a></p>"""
    }
    for key, title in TITLES.items():
        nav = []
        for page, label in TITLES.items():
            current = ' aria-current="page"' if key == page else ''
            nav.append(f'<a href="{page}.html"{current}>{label}</a>')
        body = bodies[key]
        if key in {'support', 'radering'}:
            body = body.replace('\n', ' ')
        yield key + ".html", f"""<!doctype html>
<html lang="sv"><head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<meta name="referrer" content="no-referrer">
<meta http-equiv="Content-Security-Policy" content="default-src 'none'; style-src 'unsafe-inline'; base-uri 'none'; form-action 'none'">
<meta name="tjipp-notice-sha256" content="{public['digest']}">
<title>{title} · Tjipp</title>
<style>{STYLE}</style></head>
<body><header><div><strong>Tjipp</strong>
<nav aria-label="Hjälp och villkor">{' '.join(nav)}</nav></div></header>
<main><h1>{title}</h1>{body}</main>
<footer><h2>Kontakta oss</h2>{paragraph("controller")}{paragraph("contact")}
<small>Registreringsinformation {escape(notice["version"])}</small></footer></body></html>
"""


def build(policy_path, destination):
    policy = read_policy(policy_path)
    pages = dict(render(policy))
    destination.mkdir(parents=True, exist_ok=False)
    for name, html in pages.items():
        (destination / name).write_text(html, encoding="utf-8")
    return policy.digest


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("policy", type=Path)
    parser.add_argument("destination", type=Path)
    args = parser.parse_args()
    print(build(args.policy, args.destination))
