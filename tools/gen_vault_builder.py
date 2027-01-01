"""Textures, models and texts of the vault builder block and its menu. Run from the repository root."""
import json
import math
import random

from PIL import Image, ImageDraw

RES = "src/main/resources"
A = f"{RES}/assets/radiation"
rnd = random.Random(76)
BLUE, LINE, PALE = (24, 58, 104), (96, 150, 214), (214, 232, 250)
STEEL, DARK, YELLOW, BLACK = (104, 112, 122), (62, 68, 76), (232, 188, 48), (26, 26, 28)


def write(path, obj):
    with open(path, "w", encoding="utf-8") as f:
        json.dump(obj, f, indent=2, ensure_ascii=False)
        f.write("\n")


def noise(img, n):
    px = img.load()
    for y in range(16):
        for x in range(16):
            d = rnd.randint(-n, n)
            px[x, y] = tuple(max(0, min(255, c + d)) for c in px[x, y][:3]) + (255,)
    return img


def hazard(d, y0, y1):
    for y in range(y0, y1 + 1):
        for x in range(16):
            d.point((x, y), fill=YELLOW if (x + y) // 2 % 2 == 0 else BLACK)


def case():
    img = Image.new("RGBA", (16, 16), STEEL + (255,))
    d = ImageDraw.Draw(img)
    d.rectangle([0, 0, 15, 15], outline=DARK)
    return img, d


side, d = case()
hazard(d, 13, 15)
for p in [(2, 2), (13, 2), (2, 10), (13, 10)]:
    d.point(p, fill=DARK)
d.rectangle([4, 4, 11, 8], outline=DARK)
noise(side, 4).save(f"{A}/textures/block/vault_builder_side.png")

top, d = case()
d.rectangle([2, 2, 13, 13], fill=BLUE, outline=BLACK)          # a floor plan on a drawing board
for r in ([3, 6, 5, 9], [6, 5, 9, 10], [10, 4, 12, 6], [10, 9, 12, 11]):
    d.rectangle(r, outline=PALE)
d.line([(10, 7), (12, 7)], fill=LINE)
noise(top, 2).save(f"{A}/textures/block/vault_builder_top.png")

front, d = case()
hazard(d, 13, 15)
d.rectangle([1, 1, 14, 12], fill=BLUE, outline=BLACK)          # the cog door as a blueprint
for y in range(2, 12):
    for x in range(2, 14):
        r = math.hypot(x - 7.5, y - 6.5)
        a = math.degrees(math.atan2(y - 6.5, x - 7.5)) % 45
        if 2.9 <= r < 4 or 4 <= r < 5.1 and 12 < a < 34 or r < 1.2:
            d.point((x, y), fill=YELLOW if r >= 2.9 else PALE)
noise(front, 2).save(f"{A}/textures/block/vault_builder_front.png")

write(f"{A}/models/block/vault_builder.json", {"parent": "minecraft:block/orientable", "textures": {
    "front": "radiation:block/vault_builder_front", "side": "radiation:block/vault_builder_side", "top": "radiation:block/vault_builder_top"}})
write(f"{A}/blockstates/vault_builder.json", {"variants": {f"facing={f}": {"model": "radiation:block/vault_builder", **({"y": r} if r else {})}
                                                         for f, r in [("north", 0), ("east", 90), ("south", 180), ("west", 270)]}})
write(f"{A}/items/vault_builder.json", {"model": {"type": "minecraft:model", "model": "radiation:block/vault_builder"}})

B = "vault.radiation.builder."
R = "vault.radiation.room."
TEXTS = {
    "block.radiation.vault_builder": ("Vault Builder", "Bunker-Baumeister"),
    "block.radiation.vault_builder.desc": ("Operators only. Right-click to choose the rooms; the vault is built behind this block, away from you.",
                                           "Nur für Operatoren. Mit Rechtsklick wählst du die Räume; der Bunker entsteht hinter dem Block, von dir weg."),
    B + "title": ("Vault Builder", "Bunker-Baumeister"),
    B + "number": ("Vault number", "Nummer"),
    B + "depth": ("Depth", "Tiefe"),
    B + "quarters": ("Quarters", "Quartiere"),
    B + "furnished": ("Furniture and supplies", "Möbel und Vorräte"),
    B + "size": ("%s blocks long, %s rooms", "%s Blöcke lang, %s Räume"),
    B + "plan": ("Floor plan, entrance left", "Grundriss, Eingang links"),
    B + "powered": ("Wired with Gridworks: every room has its breaker, and the generator room feeds them all.",
                    "Mit Gridworks verkabelt: Jeder Raum hat seine Sicherung, der Generatorraum versorgt alle."),
    B + "unpowered": ("Without a generator room, the lamps stay dark until you connect 230 V to the cable under the floor.",
                      "Ohne Generatorraum bleiben die Lampen dunkel, bis du 230 V an das Kabel unter dem Boden anschließt."),
    B + "no_grid": ("Gridworks is not installed: the vault gets lamps that need no power.",
                    "Gridworks ist nicht installiert: Der Bunker bekommt Lampen, die keinen Strom brauchen."),
    B + "build": ("Build", "Bauen"),
    B + "build_anyway": ("Build anyway", "Trotzdem bauen"),
    B + "in_the_way": ("In the way: %s (chests, machines and the like). They would be replaced; Undo brings them back.",
                       "Im Weg: %s (Truhen, Maschinen und Ähnliches). Sie würden ersetzt; Rückgängig bringt sie zurück."),
    B + "built": ("This block has built its vault. Undo puts everything back the way it was before.",
                  "Dieser Block hat seinen Bunker gebaut. Rückgängig stellt alles wieder so her, wie es vorher war."),
    B + "undo": ("Undo", "Rückgängig"),
    B + "undo_confirm": ("The vault goes, with everything that has been put into it since. Sure?",
                         "Der Bunker verschwindet mit allem, was seither hineingekommen ist. Sicher?"),
    B + "undo_yes": ("Yes, remove the vault", "Ja, Bunker entfernen"),
    B + "no_room": ("There is no room for a vault at this height.", "In dieser Höhe ist kein Platz für einen Bunker."),
    B + "operators": ("Only operators can use the vault builder.", "Den Bunker-Baumeister können nur Operatoren benutzen."),
    B + "busy": ("This vault is still being worked on.", "An diesem Bunker wird noch gearbeitet."),
    B + "built_already": ("This block has already built a vault. Undo it first, or place another block.",
                          "Dieser Block hat schon einen Bunker gebaut. Mach ihn erst rückgängig oder setz einen weiteren Block."),
    B + "building": ("Building the vault: %s %%", "Der Bunker wird gebaut: %s %%"),
    B + "undoing": ("Removing the vault: %s %%", "Der Bunker wird entfernt: %s %%"),
    B + "done": ("Vault %s is ready.", "Bunker %s ist fertig."),
    B + "undone": ("Everything is as it was before.", "Alles ist wieder wie vorher."),
    B + "failed": ("That did not work; details are in the server log.", "Das hat nicht geklappt; Einzelheiten stehen im Server-Log."),
    B + "undo_failed": ("The record of what was here before cannot be read.", "Die Aufzeichnung des früheren Zustands lässt sich nicht lesen."),
    "vault.radiation.sign.vault": ("Vault %s", "Bunker %s"),
    R + "atrium": ("Atrium", "Atrium"),
    R + "power": ("Generator room", "Generatorraum"),
    R + "overseer": ("Overseer's office", "Aufseherbüro"),
    R + "cafeteria": ("Cafeteria", "Cafeteria"),
    R + "clinic": ("Clinic", "Krankenstation"),
    R + "water": ("Water plant", "Wasserwerk"),
    R + "hydroponics": ("Hydroponics", "Hydroponik"),
    R + "storage": ("Storage", "Lager"),
    R + "security": ("Security", "Sicherheit"),
    R + "classroom": ("Classroom", "Klassenzimmer"),
    R + "workshop": ("Workshop", "Werkstatt"),
    R + "recreation": ("Recreation", "Freizeitraum"),
    R + "quarters": ("Quarters", "Quartier"),
}
for i, lang in enumerate(("en_us", "de_de")):
    path = f"{A}/lang/{lang}.json"
    data = json.load(open(path, encoding="utf-8"))
    data.update({k: v[i] for k, v in TEXTS.items()})
    write(path, data)
