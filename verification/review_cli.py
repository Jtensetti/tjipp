"""Private operator station. Never export pictures or hold a DB lock during review."""
import argparse
from datetime import datetime
import io
from pathlib import Path
import secrets
import sys
import time
from zoneinfo import ZoneInfo

import manual_review


def display(images, *, proposal=False):
    """Deliberately no default decision. Load only the bounded JPEG transcodes."""
    import tkinter as tk
    from tkinter import messagebox, ttk
    from PIL import Image, ImageTk
    root = tk.Tk()
    root.title('Tjipp · Manuell granskning')
    result = None
    tabs = ttk.Notebook(root)
    tabs.pack(fill='both', expand=True)
    photos = {}
    visited = set()
    try:
        for label, raw in images.items():
            with Image.open(io.BytesIO(raw), formats=['JPEG']) as frame:
                if max(frame.size) > 1280: raise ValueError('image dimensions')
                frame.thumbnail((max(1, root.winfo_screenwidth()//2-60),
                                 max(1, root.winfo_screenheight()-240)))
                photos[label] = ImageTk.PhotoImage(frame)
        for label, title in [('front','Rakt fram'), ('left','Vänster'), ('right','Höger')]:
            page = ttk.Frame(tabs, padding=10)
            tabs.add(page, text=title)
            for column, key in enumerate(('document', label)):
                ttk.Label(page, text='Id-handling' if not column else title).grid(row=0, column=column)
                ttk.Label(page, image=photos[key]).grid(row=1, column=column, padx=4)
        actions = ttk.Frame(root, padding=12)
        actions.pack(fill='x')
        positive = 'Föreslå godkännande' if proposal else 'Godkänn'
        def decide(yes):
            nonlocal result
            if yes and len(visited) != 3: return
            prompt = (positive + ' efter jämförelse av samtliga bilder?') if yes else 'Avslå och radera granskningsbilderna?'
            if messagebox.askyesno('Bekräfta beslut', prompt, default='no', parent=root):
                result = yes
                root.quit()
        ttk.Button(actions, text='Stäng utan beslut', command=root.quit).pack(side='left')
        accept = ttk.Button(actions, text=positive, command=lambda: decide(True), state='disabled')
        accept.pack(side='right', padx=8)
        ttk.Button(actions, text='Avslå', command=lambda: decide(False)).pack(side='right')
        def seen(event):
            visited.add(tabs.index('current'))
            if len(visited) == 3: accept.configure(state='normal')
        tabs.bind('<<NotebookTabChanged>>', seen)
        root.protocol('WM_DELETE_WINDOW', root.quit)
        root.after(300_000, root.quit)
        root.mainloop()
    finally:
        root.destroy()
    return result


def listing(rows):
    for ident, deadline in rows:
        print(ident, datetime.fromtimestamp(deadline, ZoneInfo('Europe/Stockholm')).isoformat())


def local(wallet, command, ident=None):
    if command == 'list':
        with wallet.transaction() as db:
            listing(db.execute('SELECT credential,deadline FROM manual_reviews WHERE deadline>? ORDER BY deadline LIMIT 100',
                               (int(wallet.clock()),)))
    elif command == 'expire':
        with wallet.transaction() as db:
            print(manual_review.expire(db, int(wallet.clock())))
    elif command == 'review':
        decision = display(wallet.review(ident))
        if decision is None: return
        reference = secrets.token_hex(16)
        wallet.decide_review(ident, reference, approve=decision)
        print(reference)
    else: raise ValueError('unknown action')


def cluster(db, args, vault=None):
    if args.command == 'list':
        listing(db.execute('SELECT * FROM list_reviews() ORDER BY deadline LIMIT 100'))
    elif args.command == 'expire':
        print(manual_review.expire(db, int(time.time())))
    elif args.command == 'review':
        ident = args.credential
        with db.transaction():
            version, sealed = db.execute('SELECT * FROM open_review(%s)', (ident,)).fetchone()
            images = manual_review.unseal(vault, ident, version, sealed)
        decision = display(images, proposal=True)
        if decision is None: return
        if decision:
            print(db.execute('SELECT request_activation(%s,%s,24)', (ident, secrets.token_hex(16))).fetchone()[0])
        else:
            db.execute('SELECT decline_review(%s)', (ident,))
    else: raise ValueError('unknown action')


def main():
    parser = argparse.ArgumentParser()
    source = parser.add_mutually_exclusive_group(required=True)
    source.add_argument('--sqlite', type=Path)
    source.add_argument('--database-file')
    commands = parser.add_subparsers(dest='command', required=True)
    commands.add_parser('list')
    commands.add_parser('expire')
    review = commands.add_parser('review')
    review.add_argument('credential')
    review.add_argument('--bao-address')
    review.add_argument('--bao-token-file')
    review.add_argument('--bao-ca')
    args = parser.parse_args()
    if args.sqlite:
        from revocation import configured_wallet
        if not args.sqlite.is_absolute() or not args.sqlite.is_file(): raise ValueError('missing registry')
        return local(configured_wallet(args.sqlite, 'local-operator'), args.command, getattr(args,'credential',None))
    import psycopg
    from postgres import connection_options
    from serve import private_file
    from transit import TransitVault
    vault = None
    if args.command == 'review':
        if not (args.bao_address and args.bao_token_file): parser.error('OpenBao settings required')
        vault = TransitVault(args.bao_address, args.bao_token_file, args.bao_ca)
    options = connection_options(private_file(args.database_file).decode().strip())
    with psycopg.connect(**options, autocommit=True) as db:
        cluster(db, args, vault)


if __name__ == '__main__':
    try: main()
    except Exception:
        print('Åtgärden kunde inte genomföras. Kontrollera ärendets status, behörighet och konfiguration.',file=sys.stderr)
        raise SystemExit(2)
