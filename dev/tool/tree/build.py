"""作業台の技術ツリー。表を直して `python dev/tool/tree/build.py` で全レシピの "tree" を書き直す。

1行 = 1本の鎖で、各機は同じ行の1つ前を作ると解放される。from は行の先頭の解放条件(無ければ最初から作れる)。
rank は時代: 1=大戦 2=冷戦前期 3=冷戦後期 4=現代 5=次世代。
"""
import json
from pathlib import Path

RECIPES = Path(__file__).resolve().parents[3] / "common/src/main/resources/data/ashvehicles/recipe"

# 国, 役割, "id:rank ...", from
TABLE = [
    ("us", "fighter", "p_51:1 f_100d:2 f_104g:2 f_15:3 f_16:3 f_16xl:3 f_22:4", None),
    ("us", "naval", "f4u:1 f_4:2 f_14:3 fa_18e:4 f_35b:4", None),
    ("us", "attacker", "a_1:2 a_6:2 f_111:2 a_10:3 av_8b:3 f_117:3", "f4u"),
    ("us", "bomber", "b-52:2 b_1:3 b_2:4 b_21:5", "p_51"),
    ("us", "attack_heli", "ah-64:3 rah_66:4", "mh_6"),
    ("us", "heli", "mh_6:2 ch_47:2 uh_60:3 mh_60m:4", None),
    ("us", "transport", "c_130:2 ac_130u:4", "p_51"),
    ("us", "recon", "sr_71:2 mq_9:4 x_47b:4 sr_72:5", "f_100d"),
    ("us", "armor", "m4_sherman:1 m3a3_bradley:3 m1a2:4", None),
    ("us", "artillery", "m_777:4", None),
    ("us", "ship", "ciws_phalanx:3 ddg125:4 cvn73:4", None),
    ("us", "ship", "missouri:1", None),
    ("us", "ship", "lcu1610:3", None),
    ("eu", "ship", "nelson:1", None),
    ("eu", "ship", "lcu_mk10:4", None),

    ("ru", "fighter", "yak_9:1 mig_19s:2 mig_21mf:2 mig_23:3 mig_29:3 mig_31:3 mig_35:4", None),
    ("ru", "heavy_fighter", "su_27:3 su_33:3 su_30sm:4 su_47:4 su_57:5 su_75:5", "mig_23"),
    ("ru", "attacker", "su_25:3 su_24:3 su_34:4", "mig_21mf"),
    ("ru", "bomber", "tu_95:2", "yak_9"),
    ("ru", "attack_heli", "ka_52:4", "su_25"),
    ("ru", "armor", "t_34_85:1 kv_1:1 kv_2:1 is_2:1 t_64bv:3 t_80bv:3 t_80u:3 t_90m:4 bmpt:4", None),
    ("ru", "ifv", "mt_lb:2 btr_80:3 bmd_4:4 bmp_1ts:4", None),
    ("us", "air_defense", "adats:3", None),
    ("de", "armor", "a7v:1", None),
    ("de", "artillery", "flak_88:1", None),
    ("ru", "artillery", "d_30:2 bm_21:2 2s1_gvozdika:3 tos:3 grim_2:4", None),
    ("ru", "air_defense", "zu_23:2 pantsir_s1:4", None),
    ("ru", "transport", "kamaz_5350:4", None),

    ("de", "fighter", "bf_109g:1 me_262:1", None),
    ("de", "attacker", "ju_87d:1 tornado:3", None),
    ("de", "heli", "ch_53g:2", None),
    ("de", "armor", "tiger_1:1 panther:1 leopard_2a4:3 leopard_2a6:4", None),
    ("de", "armor", "jagdtiger:1 maus:1", "panther"),
    ("de", "artillery", "pzh_2000:4", None),
    ("de", "air_defense", "gepard:3", None),

    ("eu", "fighter", "spitfire:1 mirage_2000:3 rafale:4", None),
    ("eu", "fighter", "kfir:3", "spitfire"),
    ("eu", "fighter", "jas_39:3 eurofighter:4", "spitfire"),
    ("eu", "fighter", "cr_42:1 c_202:1 g_55:1", None),
    ("eu", "attacker", "g_91:2 mb_339:3 amx:3 m_346:4", "g_55"),
    ("eu", "bomber", "sm_79:1", "cr_42"),
    ("eu", "attack_heli", "a_129:3", "g_91"),
    ("eu", "armor", "cv_90:4 kf41:4", None),
    ("eu", "armor", "of40:3 ariete:4 centauro:4 freccia:4", None),
    ("eu", "armor", "churchill:1 merkava:4", None),
    ("eu", "armor", "challenger_2:4", "churchill"),
    ("eu", "armor", "fv721:3", "churchill"),
    ("eu", "armor", "strv_103:3", None),
    ("eu", "armor", "leclerc:4", None),
    ("eu", "air_defense", "otomatic:3", None),

    ("jp", "fighter", "a6m2:1 f_2:4", None),
    ("jp", "air_defense", "type81:3 type87:4", None),
    ("jp", "attack_heli", "ah_1s:3", None),
    ("jp", "armor", "chi_ha:1 type90:3 type10:4 type16:4", None),
    ("jp", "ship", "yamato:1", None),

    # 架空機。解放は別の国の機体からでよい(線は引かれず、吹き出しに条件が出る)
    ("fiction", "fighter", "adfx_02:5", "f_22"),
    ("fiction", "armor", "p_1000:5", "leopard_2a6"),

    ("cn", "fighter", "j_20:4 j_36:5", None),
]

def nodes():
    out = {}
    for row, (nation, role, chain, first) in enumerate(TABLE):
        previous = first
        for entry in chain.split():
            name, rank = entry.split(":")
            assert name not in out, f"{name} が2回ある"
            out[name] = {"nation": nation, "role": role, "row": row, "rank": int(rank)}
            if previous:
                out[name]["requires"] = f"ashvehicles:{previous}"
            previous = name
    return out


def check(tree, recipes):
    built = {n for n, r in recipes.items()
             if r["type"] == "ashvehicles:vehicle_crafting" and r.get("tab", "vehicle") == "vehicle"}
    assert built == set(tree), f"表に無い: {built - set(tree)} / レシピに無い: {set(tree) - built}"
    for name, node in tree.items():
        parent = node.get("requires", "").removeprefix("ashvehicles:")
        if parent:
            assert node["nation"] == "fiction" or tree[parent]["nation"] == node["nation"], f"{name}: 別の国の {parent}"
            assert tree[parent]["rank"] <= node["rank"], f"{name}: {parent} より古い"
        assert len(recipes[name]["materials"]) <= 7, f"{name}: 素材が7種を超える"


def main():
    recipes = {p.stem: json.loads(p.read_text(encoding="utf-8")) for p in RECIPES.glob("*.json")}
    tree = nodes()
    check(tree, recipes)
    for name, node in tree.items():
        recipes[name]["tree"] = node
        (RECIPES / f"{name}.json").write_text(
            json.dumps(recipes[name], indent=2) + "\n", encoding="utf-8", newline="\n")
    print(f"{len(tree)} recipes")


if __name__ == "__main__":
    main()
