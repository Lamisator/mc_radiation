"""Textures, models, recipes, tags and texts of the sensors. Run from the repository root."""
import json
import math
import random

from PIL import Image, ImageDraw

RES = "src/main/resources"
A = f"{RES}/assets/radiation"
D = f"{RES}/data"
rnd = random.Random(117)
CASE, DARK, EDGE, BLACK = (128, 134, 132), (70, 76, 78), (160, 166, 164), (22, 26, 24)
YELLOW, GREEN, RED, BLUE, PALE = (236, 192, 52), (74, 230, 110), (226, 62, 44), (84, 150, 220), (222, 228, 222)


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


def case():
    img = Image.new("RGBA", (16, 16), CASE + (255,))
    d = ImageDraw.Draw(img)
    d.rectangle([0, 0, 15, 15], outline=DARK)
    d.line([(1, 1), (14, 1)], fill=EDGE)
    d.line([(1, 1), (1, 14)], fill=EDGE)
    for p in [(2, 2), (13, 2), (2, 13), (13, 13)]:
        d.point(p, fill=BLACK)
    return noise(img, 4), ImageDraw.Draw(img)


side, d = case()
for y in (5, 7, 9):
    d.line([(4, y), (11, y)], fill=DARK)
side.save(f"{A}/textures/block/sensor_side.png")

back, d = case()
d.ellipse([5, 5, 10, 10], fill=BLACK, outline=DARK)
d.point([(7, 7), (8, 8)], fill=YELLOW)
back.save(f"{A}/textures/block/sensor_back.png")


def radiation():
    img, d = case()
    for y in range(16):                                      # the trefoil
        for x in range(16):
            r = math.hypot(x - 7.5, y - 6.5)
            a = (math.degrees(math.atan2(y - 6.5, x - 7.5)) + 90) % 120
            if r < 5.4:
                d.point((x, y), fill=BLACK if r < 1.2 or r > 2 and 30 < a < 90 else YELLOW)
    d.rectangle([3, 13, 10, 13], fill=BLACK)
    d.line([(3, 13), (6, 13)], fill=GREEN)
    return img


def weather():
    img, d = case()
    d.rectangle([3, 3, 12, 9], fill=(40, 66, 92), outline=BLACK)
    d.ellipse([8, 4, 11, 7], fill=YELLOW)
    d.rectangle([4, 6, 9, 7], fill=PALE)
    d.rectangle([5, 5, 7, 5], fill=PALE)
    d.point([(5, 8), (7, 8), (9, 8)], fill=BLUE)
    d.line([(3, 12), (12, 12)], fill=BLACK)
    d.line([(3, 12), (7, 12)], fill=RED)
    return img


def motion():
    img, d = case()
    d.ellipse([3, 3, 12, 12], fill=BLACK, outline=DARK)
    d.ellipse([5, 5, 10, 10], fill=(96, 20, 22))
    d.ellipse([6, 6, 8, 8], fill=RED)
    d.point((6, 6), fill=PALE)
    return img


def seismic():
    img, d = case()
    d.rectangle([2, 4, 13, 11], fill=(228, 222, 196), outline=BLACK)
    trace = [7, 8, 7, 5, 10, 6, 9, 7, 8, 7]
    d.line([(3 + i, y) for i, y in enumerate(trace)], fill=RED)
    d.point((13, 13), fill=GREEN)
    return img


SENSORS = {
    "radiation_sensor": (radiation, "minecraft:glowstone_dust",
                         ("Radiation Sensor", "Strahlungssensor"),
                         ("Measures the dose rate in front of it. Right-click to read it; works with comparators and ComputerCraft.",
                          "Misst die Dosisleistung vor sich. Mit Rechtsklick liest du sie ab; arbeitet mit Komparatoren und ComputerCraft.")),
    "weather_sensor": (weather, "minecraft:copper_ingot",
                       ("Weather Sensor", "Wettersensor"),
                       ("Temperature, wind, rain and thunder. Right-click to read it; works with comparators and ComputerCraft.",
                        "Temperatur, Wind, Regen und Gewitter. Mit Rechtsklick liest du ihn ab; arbeitet mit Komparatoren und ComputerCraft.")),
    "motion_sensor": (motion, "minecraft:ender_pearl",
                      ("Motion Sensor", "Bewegungsmelder"),
                      ("Sees who and what moves within 16 blocks in front of it. Works with comparators and ComputerCraft.",
                       "Sieht, wer und was sich im Umkreis von 16 Blöcken vor ihm aufhält. Arbeitet mit Komparatoren und ComputerCraft.")),
    "seismic_sensor": (seismic, "minecraft:amethyst_shard",
                       ("Seismic Sensor", "Seismischer Sensor"),
                       ("Feels explosions, with strength, distance and bearing. Works with comparators and ComputerCraft.",
                        "Spürt Explosionen mit Stärke, Entfernung und Richtung. Arbeitet mit Komparatoren und ComputerCraft.")),
}
ROT = {"north": {}, "east": {"y": 90}, "south": {"y": 180}, "west": {"y": 270}, "up": {"x": 270}, "down": {"x": 90}}
TEXTS = {
    "sensor.radiation.radiation": ("%s rad/s (peak %s)", "%s rad/s (Höchstwert %s)"),
    "sensor.radiation.weather": ("%s, %s °C, wind from %s° at %s m/s", "%s, %s °C, Wind aus %s° mit %s m/s"),
    "sensor.radiation.motion": ("%s players, %s monsters, %s animals", "%s Spieler*innen, %s Monster, %s Tiere"),
    "sensor.radiation.seismic": ("Magnitude %s, %s blocks away, bearing %s°, %s s ago", "Stärke %s, %s Blöcke entfernt, Richtung %s°, vor %s s"),
    "sensor.radiation.seismic.quiet": ("No explosion so far", "Bisher keine Explosion"),
    "sensor.radiation.sky.clear": ("clear", "klar"),
    "sensor.radiation.sky.overcast": ("overcast", "bedeckt"),
    "sensor.radiation.sky.rain": ("rain", "Regen"),
    "sensor.radiation.sky.snow": ("snow", "Schnee"),
    "sensor.radiation.sky.thunder": ("thunderstorm", "Gewitter"),
    "block.radiation.vault_console.locked": ("The vault door is locked. A vault terminal unlocks it.",
                                             "Das Bunkertor ist verriegelt. Ein Bunker-Terminal entriegelt es."),
    "block.radiation.vault_console.locked_creative": ("The vault door is locked. Sneak and use the console to unlock it (creative mode).",
                                                      "Das Bunkertor ist verriegelt. Schleich und benutz die Konsole, um es zu entriegeln (Kreativmodus)."),
    "vault.radiation.builder.computers": ("Computers and sensors", "Computer und Sensoren"),
    "vault.radiation.room.studio": ("Radio studio", "Funkstudio"),
}

for name, (draw, part, title, desc) in SENSORS.items():
    draw().save(f"{A}/textures/block/{name}.png")
    write(f"{A}/models/block/{name}.json", {"parent": "minecraft:block/cube", "textures": {
        "particle": "radiation:block/sensor_side", "north": f"radiation:block/{name}", "south": "radiation:block/sensor_back",
        **{s: "radiation:block/sensor_side" for s in ("east", "west", "up", "down")}}})
    write(f"{A}/blockstates/{name}.json", {"variants": {f"facing={f}": {"model": f"radiation:block/{name}", **r} for f, r in ROT.items()}})
    write(f"{A}/items/{name}.json", {"model": {"type": "minecraft:model", "model": f"radiation:block/{name}"}})
    write(f"{D}/radiation/loot_table/blocks/{name}.json", {"type": "minecraft:block", "pools": [{"rolls": 1, "condition": {"type": "minecraft:survives_explosion"},
          "entries": [{"type": "minecraft:item", "name": f"radiation:{name}"}]}], "random_sequence": f"radiation:blocks/{name}"})
    write(f"{D}/radiation/recipe/{name}.json", {"type": "minecraft:crafting_shaped", "category": "redstone",
          "key": {"I": "minecraft:iron_ingot", "G": "minecraft:glass_pane", "R": "minecraft:redstone", "P": part},
          "pattern": ["IGI", "IPI", "IRI"], "result": {"id": f"radiation:{name}"}})
    TEXTS[f"block.radiation.{name}"] = title
    TEXTS[f"block.radiation.{name}.desc"] = desc

for tag in ("minecraft/tags/block/mineable/pickaxe", "minecraft/tags/block/blocks_motion_no_leaves", "radiation/tags/block/shielding_concrete"):
    data = json.load(open(f"{D}/{tag}.json", encoding="utf-8"))
    data["values"] += [f"radiation:{n}" for n in SENSORS if f"radiation:{n}" not in data["values"]]
    write(f"{D}/{tag}.json", data)
for i, lang in enumerate(("en_us", "de_de")):
    path = f"{A}/lang/{lang}.json"
    data = json.load(open(path, encoding="utf-8"))
    data.update({k: v[i] for k, v in TEXTS.items()})
    write(path, data)
