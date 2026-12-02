"""Read the Part 1 PostgreSQL database and materialize the proposed MongoDB model.

The script never drops a database or collection. By default it exports JSON only.
MongoDB writes require the explicit --apply flag and use upserts keyed by legacy IDs.
"""

from __future__ import annotations

import argparse
import datetime as dt
import json
import os
import re
from pathlib import Path
from urllib.parse import parse_qsl, urlencode, urlsplit, urlunsplit

from dotenv import load_dotenv


load_dotenv(Path(__file__).with_name(".env"), override=True)


TABLES = (
    "artefato", "artefato_tipo", "aventura", "batalha", "batalha_ser", "deus",
    "forja", "heroi", "local", "maldicao", "material", "metamorfose", "monstro",
    "mortal", "oraculo", "poder", "poder_ser", "poder_tipo", "profecia",
    "profecia_aventura", "profecia_ser", "semideus", "ser", "ser_aventura",
    "ser_maldicao", "tita", "vilao",
)

# Unique constraints preserve the PostgreSQL rules. Query indexes mirror mongo-init.js.
MONGO_INDEXES = {
    "seres": [
        ([('nome', 1)], {"unique": True, "name": "uq_seres_nome"}),
        ([('categoria', 1), ('nome', 1), ('_id', 1)], {}),
        ([('categoria', 1), ('estadoVital', 1), ('alinhamento', 1)], {}),
        ([('atributos.grauPerigo', 1)], {}),
        ([('atributos.ascendenteDivino.id', 1)], {}),
        ([('poderes.id', 1)], {}),
        ([('maldicoes.id', 1)], {}),
        ([('aventuras.id', 1)], {}),
    ],
    "aventuras": [
        ([('nome', 1)], {"unique": True, "name": "uq_aventuras_nome"}),
        ([('batalhas.nome', 1)], {"unique": True, "sparse": True, "name": "uq_batalhas_nome"}),
        ([('status', 1), ('localId', 1), ('anoInicio', 1)], {}),
        ([('localId', 1), ('anoInicio', 1), ('_id', 1)], {}),
        ([('participantes.serId', 1)], {}),
        ([('profecias.oraculoId', 1), ('profecias.estado', 1)], {}),
    ],
    "artefatos": [
        ([('nome', 1)], {"unique": True, "name": "uq_artefatos_nome"}),
        ([('materialId', 1), ('amaldiçoado', 1)], {}),
        ([('amaldiçoado', 1), ('nome', 1), ('_id', 1)], {}),
        ([('forjas.materialId', 1), ('forjas.forjadorId', 1)], {}),
        ([('forjas.forjadorId', 1)], {}),
        ([('tipos', 1)], {}),
    ],
    "locais": [([('nome', 1), ('regiaoGeografica', 1)], {"unique": True, "name": "uq_locais_nome_regiao"})],
    "poderes": [([('nome', 1)], {"unique": True, "name": "uq_poderes_nome"})],
    "maldicoes": [([('nome', 1)], {"unique": True, "name": "uq_maldicoes_nome"})],
    "materiais": [([('nome', 1)], {"unique": True, "name": "uq_materiais_nome"})],
    "oraculos": [([('nome', 1)], {"unique": True, "name": "uq_oraculos_nome"})],
    "profecias": [
        ([('oraculoId', 1), ('dataEnunciado', 1)], {"unique": True, "name": "uq_profecias_oraculo_data"}),
        ([('estado', 1), ('oraculoId', 1)], {}),
    ],
}


def parse_sql_literal(raw: str, sql_type: str):
    raw = raw.strip()
    if raw.upper() == "NULL":
        return None
    if len(raw) >= 2 and raw[0] == "'" and raw[-1] == "'":
        value = raw[1:-1].replace("''", "'")
        if sql_type.upper().startswith("DATE"):
            return dt.date.fromisoformat(value)
        return value
    if raw.upper() in {"TRUE", "FALSE"}:
        return raw.upper() == "TRUE"
    try:
        return int(raw)
    except ValueError:
        try:
            return float(raw)
        except ValueError:
            return raw


def parse_value_tuples(block: str, sql_types: list[str]) -> list[list]:
    rows: list[list] = []
    row = None
    token = []
    depth = 0
    quoted = False
    i = 0
    while i < len(block):
        char = block[i]
        if quoted:
            token.append(char)
            if char == "'":
                if i + 1 < len(block) and block[i + 1] == "'":
                    token.append(block[i + 1])
                    i += 1
                else:
                    quoted = False
        elif char == "'":
            quoted = True
            token.append(char)
        elif char == "(":
            if depth == 0:
                row = []
                token = []
            else:
                token.append(char)
            depth += 1
        elif char == ")":
            depth -= 1
            if depth == 0:
                index = len(row)
                row.append(parse_sql_literal("".join(token), sql_types[index]))
                rows.append(row)
                row = None
                token = []
            else:
                token.append(char)
        elif char == "," and depth == 1:
            index = len(row)
            row.append(parse_sql_literal("".join(token), sql_types[index]))
            token = []
        elif depth > 0:
            token.append(char)
        i += 1
    if quoted or depth != 0:
        raise ValueError("O arquivo SQL tem um literal ou uma tupla sem fechamento.")
    return rows


def read_sql_dump(path: Path) -> dict[str, list[dict]]:
    """Parse only CREATE TABLE and INSERT statements; never execute the SQL file."""
    source = path.read_text(encoding="utf-8-sig")
    columns: dict[str, list[tuple[str, str]]] = {}
    create_pattern = re.compile(r'CREATE TABLE\s+"([^\"]+)"\s*\((.*?)\n\);', re.IGNORECASE | re.DOTALL)
    for name, body in create_pattern.findall(source):
        definitions = re.findall(
            r'^\s*"([^\"]+)"\s+([A-Z][A-Z0-9_]*(?:\s*\([^)]*\))?)',
            body,
            re.IGNORECASE | re.MULTILINE,
        )
        columns[name] = [(column, sql_type.strip()) for column, sql_type in definitions]

    tables: dict[str, list[dict]] = {name: [] for name in TABLES}
    insert_pattern = re.compile(
        r'INSERT INTO\s+"([^\"]+)"(?:\s*\((.*?)\))?\s+VALUES\s*',
        re.IGNORECASE | re.DOTALL,
    )
    for match in insert_pattern.finditer(source):
        name = match.group(1)
        if name not in tables:
            continue
        if name not in columns:
            raise ValueError(f"Não foi encontrada a definição da tabela {name}.")
        definitions = columns[name]
        if match.group(2):
            insert_columns = [item.strip().strip('"') for item in match.group(2).split(",")]
            type_by_column = dict(definitions)
            selected = [(column, type_by_column[column]) for column in insert_columns]
        else:
            selected = definitions

        i = match.end()
        quoted = False
        while i < len(source):
            char = source[i]
            if quoted:
                if char == "'":
                    if i + 1 < len(source) and source[i + 1] == "'":
                        i += 1
                    else:
                        quoted = False
            elif char == "'":
                quoted = True
            elif char == ";":
                break
            i += 1
        if i >= len(source):
            raise ValueError(f"A instrução INSERT da tabela {name} não termina com ponto e vírgula.")
        block = source[match.end():i]
        rows = parse_value_tuples(block, [sql_type for _, sql_type in selected])
        for values in rows:
            if len(values) != len(selected):
                raise ValueError(f"Quantidade de colunas incompatível no INSERT da tabela {name}.")
            tables[name].append({column: value for (column, _), value in zip(selected, values)})

    missing_tables = set(TABLES) - set(columns)
    if missing_tables:
        raise ValueError("O dump não contém as tabelas esperadas: " + ", ".join(sorted(missing_tables)))
    missing_data = [name for name in TABLES if not tables[name]]
    if missing_data:
        raise ValueError("O dump não contém INSERTs para: " + ", ".join(missing_data))
    return tables


def pg_dsn(raw: str) -> str:
    """Accept a PostgreSQL URI or the JDBC URI used by the Spring app."""
    if raw.startswith("jdbc:"):
        raw = raw.removeprefix("jdbc:")
    parts = urlsplit(raw)
    if parts.scheme not in {"postgres", "postgresql"}:
        raise ValueError("SOURCE_DATABASE_URL deve ser uma URL JDBC/PostgreSQL.")
    query = []
    for key, value in parse_qsl(parts.query, keep_blank_values=True):
        if key.lower() == "channelbinding":
            key = "channel_binding"
        query.append((key, value))
    return urlunsplit((parts.scheme, parts.netloc, parts.path, urlencode(query), parts.fragment))


def rows_by_id(rows: list[dict], field: str = "id") -> dict[int, dict]:
    return {int(row[field]): row for row in rows}


def grouped(rows: list[dict], key: str) -> dict[int, list[dict]]:
    result: dict[int, list[dict]] = {}
    for row in rows:
        result.setdefault(int(row[key]), []).append(row)
    return result


def require_ref(index: dict[int, dict], raw_id, label: str):
    if raw_id is None:
        return None
    record = index.get(int(raw_id))
    if record is None:
        raise ValueError(f"Referência órfã em {label}: id={raw_id}")
    return record


def camel_map(row: dict, fields: dict[str, str]) -> dict:
    return {target: row.get(source) for source, target in fields.items()}


def materialize(tables: dict[str, list[dict]]) -> dict[str, list[dict]]:
    """Convert the 27 relational tables into nine query-oriented collections."""
    ser = rows_by_id(tables["ser"])
    locais = rows_by_id(tables["local"])
    materiais = rows_by_id(tables["material"])
    poderes = rows_by_id(tables["poder"])
    maldicoes = rows_by_id(tables["maldicao"])
    oraculos = rows_by_id(tables["oraculo"])
    aventuras = rows_by_id(tables["aventura"])
    batalhas = rows_by_id(tables["batalha"])
    profecias = rows_by_id(tables["profecia"])

    subtype_rows = {
        "Deus": ("deus", {"Reino": "reino", "DominioDivino": "dominioDivino", "Epiteto": "epiteto", "Simbolo": "simbolo"}),
        "Semideus": ("semideus", {"HabilidadeEspecial": "habilidadeEspecial"}),
        "Mortal": ("mortal", {"Ocupacao": "ocupacao", "DataNasc": "dataNascimento", "CidadeOrigem": "cidadeOrigem"}),
        "Monstro": ("monstro", {"RegiaoDeHabitacao": "regiaoHabitacao", "GrauDePerigo": "grauPerigo", "Categoria": "categoriaMonstro"}),
        "Titã": ("tita", {"Genero": "genero", "DominioPrimordial": "dominioPrimordial", "Geracao": "geracao"}),
    }
    subtype_indexes = {
        category: rows_by_id(tables[table], "ser_id")
        for category, (table, _) in subtype_rows.items()
    }
    heroes = rows_by_id(tables["heroi"], "ser_id")
    villains = rows_by_id(tables["vilao"], "ser_id")

    power_types = grouped(tables["poder_tipo"], "poder_id")
    powers_by_being = grouped(tables["poder_ser"], "ser_id")
    curses_by_being = grouped(tables["ser_maldicao"], "ser_id")
    metamorphoses_by_being = grouped(tables["metamorfose"], "ser_id")
    adventures_by_being = grouped(tables["ser_aventura"], "ser_id")
    battles_by_being = grouped(tables["batalha_ser"], "ser_id")
    participants_by_adventure = grouped(tables["ser_aventura"], "aventura_id")
    battles_by_adventure = grouped(tables["batalha"], "aventura_id")
    battle_participants = grouped(tables["batalha_ser"], "batalha_id")
    types_by_artifact = grouped(tables["artefato_tipo"], "artefato_id")
    forges_by_artifact = grouped(tables["forja"], "artefato_id")
    prophecies_by_adventure = grouped(tables["profecia_aventura"], "aventura_id")
    beings_by_prophecy = grouped(tables["profecia_ser"], "profecia_id")
    adventures_by_prophecy = grouped(tables["profecia_aventura"], "profecia_id")

    places_docs = [
        {"_id": int(r["id"]), "nome": r["Nome"], "regiaoGeografica": r["RegiaoGeografica"],
         "deusPertencente": r["DeusPertencente"], "tipo": r["Tipo"]}
        for r in tables["local"]
    ]
    materials_docs = [
        {"_id": int(r["id"]), "nome": r["Nome"], "origemMitica": r["OrigemMitica"],
         "dureza": r["Dureza"], "caracteristicaEspecial": r["CaracteristicaEspecial"]}
        for r in tables["material"]
    ]
    powers_docs = []
    for r in tables["poder"]:
        power_id = int(r["id"])
        powers_docs.append({"_id": power_id, "nome": r["Nome"], "intensidade": r["Intensidade"],
                            "origem": r["Origem"], "tipos": [t["Tipo"] for t in power_types.get(power_id, [])]})
    curses_docs = [
        {"_id": int(r["id"]), "nome": r["Nome"], "severidade": r["Severidade"],
         "deusQueLancou": r["DeusQueLancou"], "condicaoEncerramento": r["CondicaoEncerramento"]}
        for r in tables["maldicao"]
    ]
    oracles_docs = [
        {"_id": int(r["id"]), "nome": r["Nome"], "localizacao": r["Localizacao"],
         "metodoConsulta": r["MetodoConsulta"]}
        for r in tables["oraculo"]
    ]

    beings_docs = []
    for r in tables["ser"]:
        being_id = int(r["id"])
        category = r["Categoria"]
        attrs = {}
        subtype = subtype_rows.get(category)
        if subtype:
            row = subtype_indexes[category].get(being_id)
            if row is None:
                raise ValueError(f"Ser {being_id} tem categoria {category}, mas não tem registro especializado.")
            attrs = camel_map(row, subtype[1])
            if category == "Semideus":
                divine = require_ref(ser, row["deus_ser_id"], "semideus.deus_ser_id")
                mortal = require_ref(ser, row["mortal_ser_id"], "semideus.mortal_ser_id")
                attrs["ascendenteDivino"] = {"id": int(divine["id"]), "nome": divine["Nome"]}
                attrs["ascendenteMortal"] = {"id": int(mortal["id"]), "nome": mortal["Nome"]}

        hero = heroes.get(being_id)
        villain = villains.get(being_id)
        being_powers = []
        for link in powers_by_being.get(being_id, []):
            p = require_ref(poderes, link["poder_id"], "poder_ser.poder_id")
            pid = int(p["id"])
            being_powers.append({"id": pid, "nome": p["Nome"], "intensidade": p["Intensidade"],
                                 "origem": p["Origem"], "nivelDominio": link["NivelDominio"],
                                 "tipos": [x["Tipo"] for x in power_types.get(pid, [])]})
        being_curses = []
        for link in curses_by_being.get(being_id, []):
            c = require_ref(maldicoes, link["maldicao_id"], "ser_maldicao.maldicao_id")
            being_curses.append({"id": int(c["id"]), "nome": c["Nome"], "severidade": c["Severidade"],
                                 "deusQueLancou": c["DeusQueLancou"],
                                 "condicaoEncerramento": c["CondicaoEncerramento"],
                                 "foiQuebrada": bool(link["FoiQuebrada"])})
        being_adventures = []
        for link in adventures_by_being.get(being_id, []):
            a = require_ref(aventuras, link["aventura_id"], "ser_aventura.aventura_id")
            being_adventures.append({"id": int(a["id"]), "nome": a["Nome"], "anoInicio": a["AnoInicio"],
                                     "status": a["Status"], "morreu": bool(link["SerMorreu"])})
        being_battles = []
        for link in battles_by_being.get(being_id, []):
            b = require_ref(batalhas, link["batalha_id"], "batalha_ser.batalha_id")
            a = require_ref(aventuras, b["aventura_id"], "batalha.aventura_id")
            being_battles.append({"id": int(b["id"]), "nome": b["NomeBatalha"],
                                  "resultado": b["ResultadoGeral"], "aventuraId": int(a["id"]),
                                  "aventuraNome": a["Nome"]})
        beings_docs.append({
            "_id": being_id, "nome": r["Nome"], "categoria": category,
            "estadoVital": r["EstadoVital"], "alinhamento": r["Alinhamento"],
            "atributos": attrs,
            "heroi": None if hero is None else {"motivacao": hero["Motivacao"], "mentor": hero["Mentor"]},
            "vilao": None if villain is None else {"objetivo": villain["ObjetivoMaligno"], "nivelAmeaca": villain["NivelAmeaca"]},
            "poderes": being_powers,
            "maldicoes": being_curses,
            "metamorfoses": [camel_map(m, {"FormaAssumida": "formaAssumida", "Motivo": "motivo",
                                                "IsReversivel": "reversivel", "ContextoMitico": "contextoMitico"})
                             | {"id": int(m["id"]), "reversivel": bool(m["IsReversivel"])}
                             for m in metamorphoses_by_being.get(being_id, [])],
            "aventuras": being_adventures,
            "batalhas": being_battles,
        })

    adventures_docs = []
    for r in tables["aventura"]:
        adventure_id = int(r["id"])
        place = require_ref(locais, r["local_id"], "aventura.local_id")
        participants = []
        for link in participants_by_adventure.get(adventure_id, []):
            being = require_ref(ser, link["ser_id"], "ser_aventura.ser_id")
            participants.append({"serId": int(being["id"]), "nome": being["Nome"],
                                 "categoria": being["Categoria"], "morreu": bool(link["SerMorreu"])})
        adventure_battles = []
        for b in battles_by_adventure.get(adventure_id, []):
            battle_id = int(b["id"])
            battle_people = []
            for link in battle_participants.get(battle_id, []):
                being = require_ref(ser, link["ser_id"], "batalha_ser.ser_id")
                battle_people.append({"serId": int(being["id"]), "nome": being["Nome"]})
            adventure_battles.append({"id": battle_id, "nome": b["NomeBatalha"],
                                      "resultado": b["ResultadoGeral"], "dataInicio": b["DataInicio"],
                                      "dataFim": b["DataFim"], "participantes": battle_people})
        adventure_prophecies = []
        for link in prophecies_by_adventure.get(adventure_id, []):
            prophecy = require_ref(profecias, link["profecia_id"], "profecia_aventura.profecia_id")
            oracle = require_ref(oraculos, prophecy["oraculo_id"], "profecia.oraculo_id")
            adventure_prophecies.append({"id": int(prophecy["id"]), "descricao": prophecy["DescricaoCurta"],
                                         "estado": prophecy["Estado"], "oraculoId": int(oracle["id"]),
                                         "oraculo": oracle["Nome"]})
        adventures_docs.append({
            "_id": adventure_id, "nome": r["Nome"], "anoInicio": r["AnoInicio"],
            "objetivo": r["Objetivo"], "status": r["Status"], "duracao": r["Duracao"],
            "localId": int(place["id"]),
            "local": {"id": int(place["id"]), "nome": place["Nome"],
                      "regiaoGeografica": place["RegiaoGeografica"], "tipo": place["Tipo"],
                      "deusPertencente": place["DeusPertencente"]},
            "participantes": participants, "batalhas": adventure_battles,
            "profecias": adventure_prophecies,
        })

    artifacts_docs = []
    for r in tables["artefato"]:
        artifact_id = int(r["id"])
        material = require_ref(materiais, r["material_id"], "artefato.material_id")
        forges = []
        for f in forges_by_artifact.get(artifact_id, []):
            forge_material = require_ref(materiais, f["material_id"], "forja.material_id")
            forger = require_ref(ser, f["forjador_ser_id"], "forja.forjador_ser_id")
            forges.append({"id": int(f["id"]), "materialId": int(forge_material["id"]),
                           "material": forge_material["Nome"], "forjadorId": int(forger["id"]),
                           "forjador": forger["Nome"]})
        artifacts_docs.append({
            "_id": artifact_id, "nome": r["Nome"],
            "materialId": None if material is None else int(material["id"]),
            "material": None if material is None else {"id": int(material["id"]), "nome": material["Nome"],
                "origemMitica": material["OrigemMitica"], "dureza": material["Dureza"],
                "caracteristicaEspecial": material["CaracteristicaEspecial"]},
            "poderEspecial": r["PoderEspecial"], "amaldiçoado": bool(r["IsAmaldicoado"]),
            "tipos": [x["Tipo"] for x in types_by_artifact.get(artifact_id, [])], "forjas": forges,
        })

    prophecies_docs = []
    for r in tables["profecia"]:
        prophecy_id = int(r["id"])
        oracle = require_ref(oraculos, r["oraculo_id"], "profecia.oraculo_id")
        linked_beings = []
        for link in beings_by_prophecy.get(prophecy_id, []):
            being = require_ref(ser, link["ser_id"], "profecia_ser.ser_id")
            linked_beings.append({"id": int(being["id"]), "nome": being["Nome"]})
        linked_adventures = []
        for link in adventures_by_prophecy.get(prophecy_id, []):
            adventure = require_ref(aventuras, link["aventura_id"], "profecia_aventura.aventura_id")
            linked_adventures.append({"id": int(adventure["id"]), "nome": adventure["Nome"]})
        prophecies_docs.append({
            "_id": prophecy_id, "oraculoId": int(oracle["id"]),
            "oraculo": {"id": int(oracle["id"]), "nome": oracle["Nome"], "metodoConsulta": oracle["MetodoConsulta"]},
            "dataEnunciado": r["DataEnunciado"], "descricaoCurta": r["DescricaoCurta"],
            "estado": r["Estado"], "seres": linked_beings, "aventuras": linked_adventures,
        })

    return {
        "seres": beings_docs, "aventuras": adventures_docs, "artefatos": artifacts_docs,
        "locais": places_docs, "poderes": powers_docs, "maldicoes": curses_docs,
        "materiais": materials_docs, "oraculos": oracles_docs, "profecias": prophecies_docs,
    }


def json_safe(value):
    if isinstance(value, dict):
        return {str(k): json_safe(v) for k, v in value.items()}
    if isinstance(value, list):
        return [json_safe(v) for v in value]
    if isinstance(value, (dt.datetime, dt.date)):
        return value.isoformat()
    return value


def bson_safe(value):
    """Convert PostgreSQL DATE values to BSON-compatible UTC datetimes."""
    if isinstance(value, dt.datetime):
        return value
    if isinstance(value, dt.date):
        return dt.datetime.combine(value, dt.time.min, tzinfo=dt.timezone.utc)
    if isinstance(value, dict):
        return {key: bson_safe(item) for key, item in value.items()}
    if isinstance(value, list):
        return [bson_safe(item) for item in value]
    return value


def connect_source():
    url = os.environ.get("SOURCE_DATABASE_URL", "").strip()
    user = os.environ.get("SOURCE_DATABASE_USER", "").strip()
    password = os.environ.get("SOURCE_DATABASE_PASSWORD", "")
    if not url or not user or not password:
        raise SystemExit("Defina SOURCE_DATABASE_URL, SOURCE_DATABASE_USER e SOURCE_DATABASE_PASSWORD no ambiente.")
    import psycopg
    from psycopg.rows import dict_row

    return psycopg.connect(pg_dsn(url), user=user, password=password, row_factory=dict_row)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--source-sql", type=Path, help="Lê apenas CREATE TABLE/INSERT de um dump SQL, sem executá-lo.")
    parser.add_argument("--export-dir", type=Path, help="Grava um arquivo JSON por coleção, sem conectar ao MongoDB.")
    parser.add_argument("--apply", action="store_true", help="Faz upsert no banco MongoDB indicado pelo ambiente.")
    args = parser.parse_args()
    if args.apply and args.export_dir:
        parser.error("Use --apply ou --export-dir em cada execução, não os dois juntos.")

    if args.source_sql:
        tables = read_sql_dump(args.source_sql)
        print(f"Fonte SQL lida sem execução: {args.source_sql}")
    else:
        with connect_source() as source:
            tables = {}
            for table in TABLES:
                with source.cursor() as cursor:
                    cursor.execute(f'SELECT * FROM "{table}"')
                    tables[table] = cursor.fetchall()

    documents = materialize(tables)
    print("Linhas lidas do PostgreSQL:")
    for table in TABLES:
        print(f"  {table}: {len(tables[table])}")
    print("Documentos materializados:")
    for name, docs in documents.items():
        print(f"  {name}: {len(docs)}")

    if args.export_dir:
        args.export_dir.mkdir(parents=True, exist_ok=True)
        for name, docs in documents.items():
            path = args.export_dir / f"{name}.json"
            with path.open("w", encoding="utf-8") as stream:
                json.dump([json_safe(doc) for doc in docs], stream, ensure_ascii=False, indent=2)
            print(f"Exportado: {path}")
        return

    if not args.apply:
        print("Nenhum documento foi gravado. Passe --export-dir para gerar JSON ou --apply para gravar no MongoDB.")
        return

    mongo_uri = os.environ.get("MONGODB_URI", "").strip()
    database_name = os.environ.get("MONGODB_DATABASE", "mythos_part2").strip()
    if not mongo_uri:
        raise SystemExit("Defina MONGODB_URI no ambiente antes de usar --apply.")
    if database_name.lower() in {"mitologia", "mythology", "postgres"}:
        raise SystemExit("MONGODB_DATABASE precisa ser um banco separado, por exemplo mythos_part2.")

    from pymongo import MongoClient
    from pymongo.operations import ReplaceOne

    with MongoClient(mongo_uri, serverSelectionTimeoutMS=10000) as client:
        database = client[database_name]
        for collection, indexes in MONGO_INDEXES.items():
            for keys, options in indexes:
                database[collection].create_index(keys, **options)
        counters = database["_counters"]
        for name, docs in documents.items():
            if docs:
                counters.update_one(
                    {"_id": name},
                    {"$max": {"value": max(int(doc["_id"]) for doc in docs)}},
                    upsert=True,
                )
        for name, docs in documents.items():
            if not docs:
                continue
            operations = [ReplaceOne({"_id": doc["_id"]}, bson_safe(doc), upsert=True) for doc in docs]
            result = database[name].bulk_write(operations, ordered=True)
            print(f"{name}: inseridos={result.upserted_count}; substituídos={result.modified_count}")
    print("Migração enviada por upsert. Nenhuma coleção foi apagada.")


if __name__ == "__main__":
    main()
