// Executado pelo MongoDB no primeiro início com um volume de dados vazio.
// A aplicação usa o banco mythos_part2; não altera o PostgreSQL da Parte 1.
const appDb = db.getSiblingDB("mythos_part2");

const schemas = {
  seres: {
    _id: { bsonType: ["int", "long"] }, nome: { bsonType: "string" },
    categoria: { bsonType: "string" }, estadoVital: { bsonType: "string" },
    atributos: { bsonType: "object" }, heroi: { bsonType: ["object", "null"] },
    vilao: { bsonType: ["object", "null"] }, poderes: { bsonType: "array" },
    maldicoes: { bsonType: "array" }, metamorfoses: { bsonType: "array" },
    aventuras: { bsonType: "array" }, batalhas: { bsonType: "array" }
  },
  aventuras: {
    _id: { bsonType: ["int", "long"] }, nome: { bsonType: "string" },
    anoInicio: { bsonType: ["int", "long"] }, localId: { bsonType: ["int", "long"] },
    local: { bsonType: "object" }, participantes: { bsonType: "array" },
    batalhas: { bsonType: "array" }, profecias: { bsonType: "array" }
  },
  artefatos: {
    _id: { bsonType: ["int", "long"] }, nome: { bsonType: "string" },
    materialId: { bsonType: ["int", "long", "null"] },
    material: { bsonType: ["object", "null"] }, amaldiçoado: { bsonType: "bool" },
    tipos: { bsonType: "array" }, forjas: { bsonType: "array" }
  },
  locais: { _id: { bsonType: ["int", "long"] }, nome: { bsonType: "string" } },
  poderes: { _id: { bsonType: ["int", "long"] }, nome: { bsonType: "string" }, tipos: { bsonType: "array" } },
  maldicoes: { _id: { bsonType: ["int", "long"] }, nome: { bsonType: "string" } },
  materiais: { _id: { bsonType: ["int", "long"] }, nome: { bsonType: "string" } },
  oraculos: { _id: { bsonType: ["int", "long"] }, nome: { bsonType: "string" } },
  profecias: {
    _id: { bsonType: ["int", "long"] }, oraculoId: { bsonType: ["int", "long"] },
    oraculo: { bsonType: "object" }, seres: { bsonType: "array" }, aventuras: { bsonType: "array" }
  }
};

for (const [name, properties] of Object.entries(schemas)) {
  const validator = {
    $jsonSchema: {
      bsonType: "object",
      required: ["_id"],
      properties
    }
  };
  if (appDb.getCollectionNames().includes(name)) {
    appDb.runCommand({ collMod: name, validator, validationLevel: "moderate", validationAction: "error" });
  } else {
    appDb.createCollection(name, { validator, validationLevel: "moderate", validationAction: "error" });
  }
}

appDb.seres.createIndex({ nome: 1 }, { unique: true, name: "uq_seres_nome" });
appDb.seres.createIndex({ categoria: 1, nome: 1, _id: 1 });
appDb.seres.createIndex({ categoria: 1, estadoVital: 1, alinhamento: 1 });
appDb.seres.createIndex({ "atributos.grauPerigo": 1 });
appDb.seres.createIndex({ "atributos.ascendenteDivino.id": 1 });
appDb.seres.createIndex({ "poderes.id": 1 });
appDb.seres.createIndex({ "maldicoes.id": 1 });
appDb.seres.createIndex({ "aventuras.id": 1 });
appDb.aventuras.createIndex({ nome: 1 }, { unique: true, name: "uq_aventuras_nome" });
appDb.aventuras.createIndex({ "batalhas.nome": 1 }, { unique: true, sparse: true, name: "uq_batalhas_nome" });
appDb.aventuras.createIndex({ status: 1, localId: 1, anoInicio: 1 });
appDb.aventuras.createIndex({ localId: 1, anoInicio: 1, _id: 1 });
appDb.aventuras.createIndex({ "participantes.serId": 1 });
appDb.aventuras.createIndex({ "profecias.oraculoId": 1, "profecias.estado": 1 });
appDb.artefatos.createIndex({ nome: 1 }, { unique: true, name: "uq_artefatos_nome" });
appDb.artefatos.createIndex({ materialId: 1, amaldiçoado: 1 });
appDb.artefatos.createIndex({ amaldiçoado: 1, nome: 1, _id: 1 });
appDb.artefatos.createIndex({ "forjas.materialId": 1, "forjas.forjadorId": 1 });
appDb.artefatos.createIndex({ "forjas.forjadorId": 1 });
appDb.artefatos.createIndex({ tipos: 1 });
appDb.locais.createIndex({ nome: 1, regiaoGeografica: 1 }, { unique: true, name: "uq_locais_nome_regiao" });
for (const name of ["poderes", "maldicoes", "materiais", "oraculos"]) {
  appDb[name].createIndex({ nome: 1 }, { unique: true, name: `uq_${name}_nome` });
}
appDb.profecias.createIndex({ oraculoId: 1, dataEnunciado: 1 }, { unique: true, name: "uq_profecias_oraculo_data" });
appDb.profecias.createIndex({ estado: 1, oraculoId: 1 });
