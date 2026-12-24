#!/usr/bin/env python3
"""Writes src/main/resources/shops/brands.txt from the public name-suggestion-index (BSD-3-Clause).

    npm pack name-suggestion-index && tar xzf name-suggestion-index-*.tgz
    python3 scripts/dev/brands.py package/dist/json/nsi.json

The list is generated and never edited by hand, so nothing in it can come from anybody's own payments
(AGENTS.md, public names). It holds the brands of the euro countries and those known across Europe or the world.
"""
import collections
import json
import pathlib
import re
import sys
import unicodedata

OUT = pathlib.Path(__file__).resolve().parents[2] / "src/main/resources/shops/brands.txt"

EURO = {"at", "be", "bg", "hr", "cy", "ee", "fi", "fr", "de", "gr", "ie", "it", "lv", "lt", "lu", "mt", "nl", "pt", "sk", "si", "es"}
WIDER = {"001", "150", "039", "151", "154", "155"}  # the world, Europe and its regions (UN M49)

# Which kind of src/main/resources/shops/kinds.properties a branch of the index is. A name in two of them gets the first one here.
KINDS = [
    ("supermarket", "shop/supermarket shop/frozen_food shop/wholesale"),
    ("home", "shop/doityourself shop/furniture shop/garden_centre shop/houseware shop/kitchen shop/interior_decoration shop/bed "
             "shop/paint shop/hardware shop/appliance shop/tiles shop/flooring shop/carpet shop/household_linen shop/tool_hire"),
    ("fuel", "amenity/fuel"),
    ("supermarket", "shop/convenience"),
    ("food_shop", "shop/bakery shop/pastry shop/butcher shop/cheese shop/greengrocer shop/deli shop/confectionery shop/chocolate "
                  "shop/alcohol shop/wine shop/tea shop/coffee shop/seafood shop/health_food shop/nutrition_supplements"),
    ("restaurant", "amenity/restaurant amenity/fast_food amenity/cafe amenity/bar amenity/pub amenity/ice_cream"),
    ("health", "amenity/pharmacy shop/chemist shop/optician shop/hearing_aids shop/medical_supply amenity/dentist amenity/clinic "
               "amenity/hospital healthcare/laboratory"),
    ("telecom", "shop/telecommunication office/telecommunication shop/mobile_phone"),
    ("shop", "shop/department_store shop/clothes shop/shoes shop/sports shop/outdoor shop/electronics shop/computer shop/books "
             "shop/toys shop/variety_store shop/cosmetics shop/perfumery shop/jewelry shop/watches shop/bag shop/fashion_accessories "
             "shop/stationery shop/newsagent shop/gift shop/baby_goods shop/video_games shop/hifi shop/camera shop/photo shop/pet "
             "shop/bicycle shop/second_hand shop/craft shop/fabric shop/music shop/party shop/leather"),
    ("travel", "tourism/hotel tourism/hostel tourism/caravan_site shop/travel_agency"),
    ("car_rental", "amenity/car_rental amenity/car_sharing"),
    ("car", "shop/car_repair shop/tyres shop/car_parts shop/motorcycle_repair amenity/car_wash"),
    ("sport", "leisure/fitness_centre leisure/sports_centre"),
    ("outing", "amenity/cinema leisure/indoor_play leisure/amusement_arcade leisure/escape_game tourism/theme_park leisure/bowling_alley"),
    ("personal_care", "shop/hairdresser shop/beauty shop/massage"),
    ("insurance", "office/insurance"),
    ("transit", "amenity/bicycle_rental amenity/taxi"),
]

# Brands that are also a first name or an everyday word: they count only when they are the whole name of the payee, so that a payment to
# "Alice Example" is no meal out. So does every one-word brand of three letters. Written with a "=" in front.
EVERYDAY = set("""
    adam agatha alex alice andre anker anna aurora betty bobs bosco bristol chloe christ cecil celeste claudio cora david diego didi domino
    edwin emma eva fischer florida gabor gabriels george gina hammer hoffmann hoffner julias junge jules kara keim klara konrad leon leos lili lilly
    lloyd lucy lucia luciano luna marella maria martens martinus max maes mikel morgan muller nelson nissen norah pablo paul rey roller ruth
    sacha schafers schmidt schneider sofia stella teo teodor thomas tommy ugo valentino vera vidal vito wallis wells
    action alliance alpine api argos avanti banquet beauty beep bench best beta bite boheme bonita but camper canopy cap capi carlin casino catalonia
    change cargo classic clean clear closed coach coco coin combi comet concordia continental continente costa cosmo courtyard cultura curves cutters
    dakota deco defender delta depot diesel discovery diskont dollar dreams edition element enterprise epic escort esprit euro everest expert express
    familia fantastico farmacia five fly folder forever fossil free fresh galeria gala game gama gas gate gemo genesis giant glitter globus going
    guess happ hay hell hit home hooks house humana icon infiniti innovation inside insomnia joy justice kind lagerhaus libro lime lincoln logis lotus lucid
    magenta mana mango mania marathon mark maxima mega mercator metano metro mini millennium mobil mobile motto mustang national nature natura next normal
    nova oasis occident occidental office oil okay olymp omega one only orange orchestra orient orion outfit paprika partner pause penny penta persona petrol
    picture pink plus pop porta power practical praxis premio primark prima primera primo prisma profi profile promod provinzial proxi public pulse puma quick quickly quiz
    rainbow rains reale relay replay reserved ribs rolls romantik roots royal rubis salsa saturn save seat selected shell sigma simply sky skyline smart solaris
    sonic spar sprint sprinter stadium star steps storck story subway sumo tango tempo tiger tigre tigros top topaz total trademark tribe triumph typo union
    universa urban valero vega velo vision viva volt wash wind winners yes yours zenith zero
""".split()) - {"shell", "primark", "spar", "subway", "mango", "saturn", "penny", "stella", "metro"}


def fold(text):
    """The same as ShopKinds.fold: lower case, no accents, only letters and digits with one space between words."""
    text = text.lower().replace("ß", "ss").replace("ø", "o").replace("æ", "ae").replace("œ", "oe").replace("ł", "l")
    plain = "".join(c for c in unicodedata.normalize("NFD", text) if not unicodedata.combining(c))
    return re.sub(r"[^a-z0-9]+", " ", re.sub(r"['’`.]", "", plain)).strip()


def here(item):
    places = item["locationSet"]
    left_out = {str(p).lower() for p in places.get("exclude", [])}
    return any(p in WIDER or p.split("-")[0].split(".")[0] in EURO - left_out for p in (str(p).lower() for p in places.get("include", [])))


def main(path):
    index = json.load(open(path, encoding="utf-8"))
    generic = json.load(open(pathlib.Path(path).with_name("genericWords.json"), encoding="utf-8"))["genericWords"]
    generic = [re.compile(g, re.I) for g in generic]
    kind_of = {}
    for kind, branches in KINDS:
        for branch in branches.split():
            for item in index["nsi"].get("brands/" + branch, {}).get("items", []):
                if not here(item):
                    continue
                tags = item["tags"]
                names = [re.sub(r"\(.*?\)", "", item["displayName"]), tags.get("brand", ""), tags.get("name", "")] + item.get("matchNames", [])
                for name in names:
                    if re.search(r"[^\W\d_]", name) and not re.search(r"[^\x00-\u024f\u2019]", name) and not any(g.search(name) for g in generic):
                        name = fold(name)
                        if len(re.sub(r"[^a-z]", "", name)) >= 3:
                            kind_of.setdefault(name, kind)
    by_kind = collections.defaultdict(list)
    for name, kind in kind_of.items():
        everyday = " " not in name and (len(name) <= 3 or name in EVERYDAY)
        by_kind[kind].append(("=" if everyday else "") + name)
    with open(OUT, "w", encoding="utf-8") as out:
        out.write("# Generated by scripts/dev/brands.py from name-suggestion-index " + index["_meta"]["version"]
                  + " (BSD-3-Clause, see LICENSE-name-suggestion-index.txt).\n"
                  "# Never edit it by hand: a name added here could come from somebody's own payments (AGENTS.md).\n"
                  "# A name with = in front counts only as the whole name of a payee.\n")
        for kind in sorted(by_kind):
            out.write("[" + kind + "]\n" + "".join(name + "\n" for name in sorted(by_kind[kind], key=lambda n: n.lstrip("="))))


main(sys.argv[1])
