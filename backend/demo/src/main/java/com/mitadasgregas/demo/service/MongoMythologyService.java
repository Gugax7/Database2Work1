package com.mitadasgregas.demo.service;

import com.mitadasgregas.demo.api.ApiException;
import com.mitadasgregas.demo.api.Requests.*;
import com.mongodb.client.model.FindOneAndUpdateOptions;
import com.mongodb.client.model.ReturnDocument;
import com.mongodb.client.model.Updates;
import java.util.*;
import java.util.regex.Pattern;
import org.bson.Document;
import org.springframework.context.annotation.Profile;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Service;

/** Application service backed by MongoDB. */
@Service
@Profile("mongo")
public class MongoMythologyService {
    private final MongoTemplate mongo;
    public MongoMythologyService(MongoTemplate mongo) { this.mongo = mongo; }

    public Map<String, Object> summary() {
        return Map.of("beings", mongo.getCollection("seres").countDocuments(),
            "adventures", mongo.getCollection("aventuras").countDocuments(),
            "artifacts", mongo.getCollection("artefatos").countDocuments(),
            "places", mongo.getCollection("locais").countDocuments(),
            "prophecies", mongo.getCollection("profecias").countDocuments());
    }

    public Map<String, Object> options() {
        var beings = all("seres"); var result = new LinkedHashMap<String, Object>();
        result.put("beings", beings.stream().map(d -> option(d, "categoria")).toList());
        result.put("gods", beings.stream().filter(d -> "Deus".equals(d.getString("categoria"))).map(d -> option(d, null)).toList());
        result.put("mortals", beings.stream().filter(d -> "Mortal".equals(d.getString("categoria"))).map(d -> option(d, null)).toList());
        result.put("places", all("locais").stream().map(d -> {
            var o = option(d, null); o.put("region", d.get("regiaoGeografica")); return o;
        }).toList());
        result.put("materials", catalogOptions("materiais"));
        result.put("powers", catalogOptions("poderes"));
        result.put("curses", catalogOptions("maldicoes"));
        result.put("oracles", catalogOptions("oraculos"));
        result.put("prophecies", all("profecias").stream().map(d -> Map.of("id", id(d), "name", Objects.toString(d.get("descricaoCurta"), ""))).toList());
        result.put("artifactTypes", distinct(all("artefatos").stream().flatMap(d -> strings(d.get("tipos")).stream()).toList()));
        result.put("alignments", distinct(beings.stream().map(d -> d.getString("alinhamento")).filter(Objects::nonNull).toList()));
        result.put("monsterCategories", distinct(beings.stream().filter(d -> "Monstro".equals(d.getString("categoria")))
            .map(d -> object(d.get("atributos")).getString("categoriaMonstro")).filter(Objects::nonNull).toList()));
        return result;
    }

    public Map<String, Object> beings(Map<String, String> filters) {
        var s = new Search(filters, "q", "category", "role", "vitalState", "alignment", "powerId", "minDanger", "monsterCategory", "divineParentId");
        s.text("q", "nome"); s.equal("category", "categoria"); s.equal("vitalState", "estadoVital"); s.equal("alignment", "alinhamento");
        if (!s.value("role").isEmpty()) {
            if (!List.of("hero", "villain").contains(s.value("role"))) throw bad("Papel inválido.");
            s.add(Criteria.where(s.value("role").equals("hero") ? "heroi" : "vilao").ne(null));
        }
        s.number("powerId", "poderes.id", 1, Integer.MAX_VALUE);
        s.number("minDanger", "atributos.grauPerigo", 1, 10, Comparison.GTE);
        s.equal("monsterCategory", "atributos.categoriaMonstro");
        s.number("divineParentId", "atributos.ascendenteDivino.id", 1, Integer.MAX_VALUE);
        return page("seres", s, Sort.by(Sort.Order.asc("nome"), Sort.Order.asc("_id")), d -> {
            var a = object(d.get("atributos"));
            return map("id", id(d), "name", d.get("nome"), "category", d.get("categoria"),
                "vitalState", d.get("estadoVital"), "alignment", d.get("alinhamento"),
                "dangerLevel", a.get("grauPerigo"), "domain", a.get("dominioDivino"),
                "hero", d.get("heroi") != null, "villain", d.get("vilao") != null);
        });
    }

    public Map<String, Object> adventures(Map<String, String> filters) {
        var s = new Search(filters, "q", "status", "localId", "beingId", "yearFrom", "yearTo", "oracleId", "prophecyState");
        s.text("q", "nome", "objetivo"); s.equal("status", "status");
        s.number("localId", "localId", 1, Integer.MAX_VALUE); s.number("beingId", "participantes.serId", 1, Integer.MAX_VALUE);
        s.number("yearFrom", "anoInicio", -100000, 100000, Comparison.GTE);
        s.number("yearTo", "anoInicio", -100000, 100000, Comparison.LTE);
        if (s.has("yearFrom") && s.has("yearTo") && s.longValue("yearFrom") > s.longValue("yearTo")) throw bad("O ano inicial deve ser menor ou igual ao ano final.");
        if (s.has("oracleId") || s.has("prophecyState")) {
            var prophecy = new ArrayList<Criteria>();
            if (s.has("oracleId")) prophecy.add(Criteria.where("oraculoId").is(s.longValue("oracleId", 1, Integer.MAX_VALUE)));
            if (s.has("prophecyState")) prophecy.add(Criteria.where("estado").is(s.value("prophecyState")));
            s.add(Criteria.where("profecias").elemMatch(and(prophecy)));
        }
        return page("aventuras", s, Sort.by(Sort.Order.asc("anoInicio"), Sort.Order.asc("_id")), d -> {
            var place = object(d.get("local"));
            return map("id", id(d), "name", d.get("nome"), "startYear", d.get("anoInicio"), "objective", d.get("objetivo"),
                "status", d.get("status"), "duration", d.get("duracao"), "localId", d.get("localId"),
                "localName", place.get("nome"), "participantCount", documents(d.get("participantes")).size());
        });
    }

    public Map<String, Object> artifacts(Map<String, String> filters) {
        var s = new Search(filters, "q", "materialId", "type", "cursed", "forgerId");
        s.text("q", "nome");
        if (s.has("cursed")) s.add(Criteria.where("amaldiçoado").is(s.booleanValue("cursed")));
        if (s.has("type")) s.add(Criteria.where("tipos").is(s.value("type")));
        if (s.has("forgerId")) {
            var forge = new ArrayList<Criteria>();
            forge.add(Criteria.where("forjadorId").is(s.longValue("forgerId", 1, Integer.MAX_VALUE)));
            if (s.has("materialId")) forge.add(Criteria.where("materialId").is(s.longValue("materialId", 1, Integer.MAX_VALUE)));
            s.add(Criteria.where("forjas").elemMatch(and(forge)));
        } else if (s.has("materialId")) {
            long materialId = s.longValue("materialId", 1, Integer.MAX_VALUE);
            s.add(new Criteria().orOperator(Criteria.where("materialId").is(materialId), Criteria.where("forjas.materialId").is(materialId)));
        }
        return page("artefatos", s, Sort.by(Sort.Order.asc("nome"), Sort.Order.asc("_id")), d ->
            map("id", id(d), "name", d.get("nome"), "specialPower", d.get("poderEspecial"),
                "cursed", d.get("amaldiçoado"), "materialName", object(d.get("material")).get("nome")));
    }

    public Map<String, Object> being(long id) {
        var d = required("seres", id); var a = object(d.get("atributos"));
        var result = map("id", id, "name", d.get("nome"), "category", d.get("categoria"),
            "vitalState", d.get("estadoVital"), "alignment", d.get("alinhamento"));
        var attributes = new LinkedHashMap<String, Object>();
        Map.ofEntries(Map.entry("reino", "Reino"), Map.entry("dominioDivino", "DominioDivino"), Map.entry("epiteto", "Epiteto"), Map.entry("simbolo", "Simbolo"),
            Map.entry("ocupacao", "Ocupacao"), Map.entry("dataNascimento", "DataNasc"), Map.entry("cidadeOrigem", "CidadeOrigem"),
            Map.entry("habilidadeEspecial", "HabilidadeEspecial"), Map.entry("regiaoHabitacao", "RegiaoDeHabitacao"), Map.entry("grauPerigo", "GrauDePerigo"),
            Map.entry("categoriaMonstro", "Categoria"), Map.entry("genero", "Genero"), Map.entry("dominioPrimordial", "DominioPrimordial"), Map.entry("geracao", "Geracao"))
            .forEach((source, target) -> { if (a.containsKey(source)) attributes.put(target, a.get(source)); });
        result.put("attributes", attributes.isEmpty() ? List.of() : List.of(attributes));
        result.put("hero", d.get("heroi") == null ? List.of() : List.of(map("motivation", object(d.get("heroi")).get("motivacao"), "mentor", object(d.get("heroi")).get("mentor"))));
        result.put("villain", d.get("vilao") == null ? List.of() : List.of(map("objective", object(d.get("vilao")).get("objetivo"), "threatLevel", object(d.get("vilao")).get("nivelAmeaca"))));
        var parents = new ArrayList<Map<String, Object>>();
        if (a.get("ascendenteDivino") != null) { var p = object(a.get("ascendenteDivino")); parents.add(map("id", p.get("id"), "name", p.get("nome"), "kind", "Divina")); }
        if (a.get("ascendenteMortal") != null) { var p = object(a.get("ascendenteMortal")); parents.add(map("id", p.get("id"), "name", p.get("nome"), "kind", "Mortal")); }
        result.put("parents", parents);
        result.put("powers", documents(d.get("poderes")).stream().map(p -> map("id", p.get("id"), "name", p.get("nome"), "intensity", p.get("intensidade"), "origin", p.get("origem"), "level", p.get("nivelDominio"))).toList());
        result.put("curses", documents(d.get("maldicoes")).stream().map(c -> map("id", c.get("id"), "name", c.get("nome"), "severity", c.get("severidade"), "caster", c.get("deusQueLancou"), "ending", c.get("condicaoEncerramento"), "broken", c.get("foiQuebrada"))).toList());
        result.put("metamorphoses", documents(d.get("metamorfoses")).stream().map(m -> map("id", m.get("id"), "form", m.get("formaAssumida"), "reason", m.get("motivo"), "reversible", m.get("reversivel"), "context", m.get("contextoMitico"))).toList());
        result.put("adventures", all("aventuras").stream().filter(x -> documents(x.get("participantes")).stream().anyMatch(p -> number(p.get("serId")) == id))
            .flatMap(x -> documents(x.get("participantes")).stream().filter(p -> number(p.get("serId")) == id)
                .map(p -> map("id", id(x), "name", x.get("nome"), "status", x.get("status"), "died", p.get("morreu")))).toList());
        result.put("battles", all("aventuras").stream().flatMap(x -> documents(x.get("batalhas")).stream()
            .filter(b -> documents(b.get("participantes")).stream().anyMatch(p -> number(p.get("serId")) == id))
            .map(b -> map("id", b.get("id"), "name", b.get("nome"), "result", b.get("resultado"), "adventureId", id(x), "adventureName", x.get("nome")))).toList());
        return result;
    }

    public Map<String, Object> adventure(long id) {
        var d = required("aventuras", id); var l = object(d.get("local"));
        var result = map("id", id, "name", d.get("nome"), "startYear", d.get("anoInicio"), "objective", d.get("objetivo"),
            "status", d.get("status"), "duration", d.get("duracao"), "localName", l.get("nome"), "region", l.get("regiaoGeografica"),
            "localType", l.get("tipo"), "localDeity", l.get("deusPertencente"));
        result.put("participants", documents(d.get("participantes")).stream().map(p -> map("id", p.get("serId"), "name", p.get("nome"), "category", p.get("categoria"), "died", p.get("morreu"))).toList());
        result.put("battles", documents(d.get("batalhas")).stream().map(b -> map("id", b.get("id"), "name", b.get("nome"), "result", b.get("resultado"), "startDate", b.get("dataInicio"), "endDate", b.get("dataFim"))).toList());
        result.put("prophecies", documents(d.get("profecias")).stream().map(p -> map("id", p.get("id"), "description", p.get("descricao"), "state", p.get("estado"), "date", prophecyDate(p.get("id")), "oracle", p.get("oraculo"), "method", oracleMethod(p.get("oraculoId")))).toList());
        return result;
    }

    public Map<String, Object> artifact(long id) {
        var d = required("artefatos", id); var material = object(d.get("material"));
        var result = map("id", id, "name", d.get("nome"), "specialPower", d.get("poderEspecial"), "cursed", d.get("amaldiçoado"),
            "materialName", material.get("nome"), "materialOrigin", material.get("origemMitica"), "hardness", material.get("dureza"),
            "materialFeature", material.get("caracteristicaEspecial"));
        result.put("types", strings(d.get("tipos")).stream().map(t -> Map.of("name", t)).toList());
        result.put("forges", documents(d.get("forjas")).stream().map(f -> map("id", f.get("id"), "material", f.get("material"), "forgerId", f.get("forjadorId"), "forger", f.get("forjador"))).toList());
        return result;
    }

    public long createBeing(Being input) {
        if (input == null) throw bad("Preencha os dados do ser.");
        String category = choice(input.category(), "Categoria", "Deus", "Mortal", "Semideus", "Monstro", "Titã");
        String state = choice(input.vitalState(), "Estado vital", "Vivo", "Morto", "Imortal", "Desconhecido");
        Attributes a = input.attributes(); if (a == null) throw bad("Preencha os atributos da categoria.");
        long id = nextId("seres"); var attrs = new Document();
        switch (category) {
            case "Deus" -> attrs.append("reino", a.realm()).append("dominioDivino", requiredText(a.divineDomain(), "Domínio divino")).append("epiteto", a.epithet()).append("simbolo", a.symbol());
            case "Mortal" -> attrs.append("ocupacao", a.occupation()).append("dataNascimento", a.birthDate()).append("cidadeOrigem", a.originCity());
            case "Semideus" -> {
                var god = required("seres", requiredId(a.divineParentId(), "Ascendente divino"));
                var mortal = required("seres", requiredId(a.mortalParentId(), "Ascendente mortal"));
                if (!"Deus".equals(god.getString("categoria")) || !"Mortal".equals(mortal.getString("categoria"))) throw bad("Os ascendentes devem ser um deus e um mortal.");
                attrs.append("ascendenteDivino", map("id", id(god), "nome", god.get("nome"))).append("ascendenteMortal", map("id", id(mortal), "nome", mortal.get("nome"))).append("habilidadeEspecial", a.specialAbility());
            }
            case "Monstro" -> attrs.append("regiaoHabitacao", a.habitat()).append("grauPerigo", optionalRange(a.dangerLevel(), "Grau de perigo", 1, 10)).append("categoriaMonstro", a.monsterCategory());
            case "Titã" -> attrs.append("genero", a.gender()).append("dominioPrimordial", a.primordialDomain()).append("geracao", optionalRange(a.generation(), "Geração", 1, Integer.MAX_VALUE));
            default -> throw bad("Categoria inválida.");
        }
        var doc = new Document("_id", id).append("nome", requiredText(input.name(), "Nome")).append("categoria", category)
            .append("estadoVital", state).append("alinhamento", input.alignment()).append("atributos", attrs)
            .append("heroi", input.hero() == null ? null : map("motivacao", input.hero().motivation(), "mentor", input.hero().mentor()))
            .append("vilao", input.villain() == null ? null : map("objetivo", requiredText(input.villain().objective(), "Objetivo do vilão"), "nivelAmeaca", range(input.villain().threatLevel(), "Nível de ameaça", 1, 10)))
            .append("poderes", new ArrayList<>()).append("maldicoes", new ArrayList<>()).append("metamorfoses", new ArrayList<>()).append("aventuras", new ArrayList<>()).append("batalhas", new ArrayList<>());
        var powerLinks = limited(input.powers()); var seenPowers = new HashSet<Long>();
        for (var link : powerLinks) {
            var embedded = powerDocument(link);
            if (!seenPowers.add(number(embedded.get("id")))) throw bad("Poder repetido.");
            doc.getList("poderes", Document.class).add(embedded);
        }
        var curseLinks = limited(input.curses()); var seenCurses = new HashSet<Long>();
        for (var link : curseLinks) {
            var embedded = curseDocument(link);
            if (!seenCurses.add(number(embedded.get("id")))) throw bad("Maldição repetida.");
            doc.getList("maldicoes", Document.class).add(embedded);
        }
        mongo.insert(doc, "seres"); return id;
    }

    public long createAdventure(Adventure input) {
        if (input == null) throw bad("Preencha os dados da aventura.");
        long localId = requiredId(input.localId(), "Local"); var place = required("locais", localId);
        int year = range(input.startYear(), "Ano de início", -100000, 100000);
        String status = choice(input.status(), "Status", "Em Andamento", "Concluida", "Fracassada", "Pendente");
        var participants = new ArrayList<Document>(); var seen = new HashSet<Long>();
        for (var link : limited(input.participants())) {
            if (link == null || !seen.add(requiredId(link.beingId(), "Participante"))) throw bad("Participante repetido ou inválido.");
            var being = required("seres", link.beingId()); participants.add(new Document("serId", id(being)).append("nome", being.get("nome")).append("categoria", being.get("categoria")).append("morreu", Boolean.TRUE.equals(link.died())));
        }
        var prophecies = new ArrayList<Document>(); var prophecyIds = new HashSet<Long>();
        for (Long prophecyId : limited(input.prophecyIds())) {
            if (!prophecyIds.add(requiredId(prophecyId, "Profecia"))) throw bad("Profecia repetida.");
            var prophecy = required("profecias", prophecyId); var oracle = object(prophecy.get("oraculo"));
            prophecies.add(new Document("id", id(prophecy)).append("descricao", prophecy.get("descricaoCurta")).append("estado", prophecy.get("estado"))
                .append("oraculoId", prophecy.get("oraculoId")).append("oraculo", oracle.get("nome")));
        }
        long id = nextId("aventuras"); var local = map("id", id(place), "nome", place.get("nome"), "regiaoGeografica", place.get("regiaoGeografica"), "tipo", place.get("tipo"), "deusPertencente", place.get("deusPertencente"));
        mongo.insert(new Document("_id", id).append("nome", requiredText(input.name(), "Nome")).append("anoInicio", year)
            .append("objetivo", requiredText(input.objective(), "Objetivo")).append("status", status).append("duracao", input.duration())
            .append("localId", localId).append("local", local).append("participantes", participants).append("batalhas", new ArrayList<>()).append("profecias", prophecies), "aventuras");
        return id;
    }

    public long createArtifact(Artifact input) {
        if (input == null) throw bad("Preencha os dados do artefato.");
        Document material = input.materialId() == null ? null : required("materiais", input.materialId());
        var forges = new ArrayList<Document>(); var seen = new HashSet<String>();
        for (var f : limited(input.forges())) {
            if (f == null) throw bad("Forja inválida.");
            var forgeMaterial = required("materiais", requiredId(f.materialId(), "Material da forja"));
            var forger = required("seres", requiredId(f.forgerId(), "Forjador"));
            if (!seen.add(f.materialId() + ":" + f.forgerId())) throw bad("Forja repetida.");
            forges.add(new Document("id", forges.size() + 1).append("materialId", id(forgeMaterial)).append("material", forgeMaterial.get("nome"))
                .append("forjadorId", id(forger)).append("forjador", forger.get("nome")));
        }
        var rawTypes = limited(input.types());
        var types = distinct(rawTypes.stream().map(t -> requiredText(t, "Tipo")).toList());
        if (types.size() != rawTypes.size()) throw bad("Tipo repetido.");
        long id = nextId("artefatos");
        var embeddedMaterial = material == null ? null : map("id", id(material), "nome", material.get("nome"), "origemMitica", material.get("origemMitica"), "dureza", material.get("dureza"), "caracteristicaEspecial", material.get("caracteristicaEspecial"));
        mongo.insert(new Document("_id", id).append("nome", requiredText(input.name(), "Nome")).append("materialId", material == null ? null : id(material))
            .append("material", embeddedMaterial).append("poderEspecial", input.specialPower()).append("amaldiçoado", Boolean.TRUE.equals(input.cursed()))
            .append("tipos", types).append("forjas", forges), "artefatos");
        return id;
    }

    public void addPower(long beingId, PowerLink link) {
        required("seres", beingId); var power = powerDocument(link);
        var filter = new Criteria().andOperator(Criteria.where("_id").is(beingId), Criteria.where("poderes.id").ne(power.get("id")));
        var result = mongo.updateFirst(Query.query(filter), new Update().push("poderes").value(power), "seres");
        if (result.getMatchedCount() == 0) throw new ApiException(409, "Esse poder já está associado ao ser.");
    }
    public void addCurse(long beingId, CurseLink link) {
        required("seres", beingId); var curse = curseDocument(link);
        var filter = new Criteria().andOperator(Criteria.where("_id").is(beingId), Criteria.where("maldicoes.id").ne(curse.get("id")));
        var result = mongo.updateFirst(Query.query(filter), new Update().push("maldicoes").value(curse), "seres");
        if (result.getMatchedCount() == 0) throw new ApiException(409, "Essa maldição já está associada ao ser.");
    }

    private Document powerDocument(PowerLink link) {
        if (link == null) throw bad("Selecione um poder."); var p = required("poderes", requiredId(link.powerId(), "Poder"));
        return new Document("id", id(p)).append("nome", p.get("nome")).append("intensidade", p.get("intensidade")).append("origem", p.get("origem"))
            .append("nivelDominio", link.level() == null ? null : range(link.level(), "Nível de domínio", 1, 10)).append("tipos", p.get("tipos"));
    }
    private Document curseDocument(CurseLink link) {
        if (link == null) throw bad("Selecione uma maldição."); var c = required("maldicoes", requiredId(link.curseId(), "Maldição"));
        return new Document("id", id(c)).append("nome", c.get("nome")).append("severidade", c.get("severidade")).append("deusQueLancou", c.get("deusQueLancou"))
            .append("condicaoEncerramento", c.get("condicaoEncerramento")).append("foiQuebrada", Boolean.TRUE.equals(link.broken()));
    }

    private long nextId(String collection) {
        Document counter = mongo.getCollection("_counters").findOneAndUpdate(
            com.mongodb.client.model.Filters.eq("_id", collection), Updates.inc("value", 1),
            new FindOneAndUpdateOptions().upsert(true).returnDocument(ReturnDocument.AFTER));
        return counter.get("value", Number.class).longValue();
    }
    private Map<String, Object> page(String collection, Search search, Sort sort, java.util.function.Function<Document, Map<String, Object>> mapper) {
        int page = search.page(); int size = search.size(); Criteria criteria = and(search.criteria);
        long total = mongo.count(Query.query(criteria), collection);
        var query = Query.query(criteria).with(sort).skip((long) page * size).limit(size);
        return map("items", mongo.find(query, Document.class, collection).stream().map(mapper).toList(), "total", total, "page", page, "size", size);
    }
    private List<Document> all(String collection) { return mongo.findAll(Document.class, collection); }
    private List<Map<String, Object>> catalogOptions(String collection) {
        return all(collection).stream().map(d -> option(d, null)).toList();
    }
    private Map<String, Object> option(Document d, String categoryKey) {
        var m = map("id", id(d), "name", d.get("nome"));
        if (categoryKey != null) m.put("category", d.get(categoryKey)); return m;
    }
    private Document required(String collection, long id) {
        var d = mongo.findById(id, Document.class, collection);
        if (d == null) throw new ApiException(404, "Registro não encontrado."); return d;
    }
    private Object prophecyDate(Object prophecyId) {
        var p = mongo.findById(number(prophecyId), Document.class, "profecias"); return p == null ? null : p.get("dataEnunciado");
    }
    private Object oracleMethod(Object oracleId) {
        if (oracleId == null) return null; var o = mongo.findById(number(oracleId), Document.class, "oraculos"); return o == null ? null : o.get("metodoConsulta");
    }
    private static List<String> distinct(List<String> source) { return source.stream().filter(Objects::nonNull).distinct().sorted().toList(); }
    private static List<String> strings(Object value) { return value instanceof List<?> list ? list.stream().filter(String.class::isInstance).map(String.class::cast).toList() : List.of(); }
    private static List<Document> documents(Object value) { return value instanceof List<?> list ? list.stream().filter(Document.class::isInstance).map(Document.class::cast).toList() : List.of(); }
    private static Document object(Object value) { return value instanceof Document d ? d : new Document(); }
    private static long id(Document d) { return number(d.get("_id")); }
    private static long number(Object value) { return value instanceof Number n ? n.longValue() : 0L; }
    private static Map<String, Object> map(Object... pairs) {
        var result = new LinkedHashMap<String, Object>();
        for (int i=0; i<pairs.length; i+=2) result.put((String)pairs[i], pairs[i+1]); return result;
    }
    private static Criteria and(List<Criteria> conditions) {
        if (conditions.isEmpty()) return new Criteria(); if (conditions.size() == 1) return conditions.getFirst();
        return new Criteria().andOperator(conditions.toArray(Criteria[]::new));
    }
    private static List<Long> safe(List<Long> source) { return source == null ? List.of() : source; }
    private static <T> List<T> safe(Collection<T> source) { return source == null ? List.of() : new ArrayList<>(source); }
    private static <T> List<T> limited(Collection<T> source) {
        var result = safe(source); if (result.size() > 100) throw bad("Adicione no máximo 100 vínculos por cadastro."); return result;
    }
    private static ApiException bad(String message) { return new ApiException(400, message); }
    private static long requiredId(Long id, String label) { if (id == null || id < 1) throw bad(label + " inválido(a)."); return id; }
    private static String requiredText(String value, String label) { if (value == null || value.isBlank()) throw bad(label + " é obrigatório(a)."); return value.trim(); }
    private static int range(Integer value, String label, int min, int max) { if (value == null || value < min || value > max) throw bad(label + " deve estar entre " + min + " e " + max + "."); return value; }
    private static Integer optionalRange(Integer value, String label, int min, int max) { return value == null ? null : range(value, label, min, max); }
    private static String choice(String value, String label, String... choices) { if (value == null || !List.of(choices).contains(value)) throw bad(label + " inválido(a)."); return value; }

    private enum Comparison { EQ, GTE, LTE }

    private static final class Search {
        private final Map<String, String> values; private final List<Criteria> criteria = new ArrayList<>();
        Search(Map<String, String> values, String... allowed) {
            this.values = values == null ? Map.of() : values; var accepted = new HashSet<>(List.of(allowed)); accepted.addAll(List.of("page", "size"));
            for (var key : this.values.keySet()) if (!accepted.contains(key)) throw bad("Filtro desconhecido: " + key);
            if (this.values.values().stream().anyMatch(v -> v.length() > 200)) throw bad("Os filtros devem ter até 200 caracteres.");
        }
        String value(String key) { return values.getOrDefault(key, "").trim(); }
        boolean has(String key) { return !value(key).isEmpty(); }
        void add(Criteria c) { criteria.add(c); }
        void text(String key, String... fields) {
            if (!has(key)) return; var rx = Pattern.compile(Pattern.quote(value(key)), Pattern.CASE_INSENSITIVE);
            var matches = Arrays.stream(fields).map(field -> Criteria.where(field).regex(rx)).toArray(Criteria[]::new);
            add(matches.length == 1 ? matches[0] : new Criteria().orOperator(matches));
        }
        void equal(String key, String field) { if (has(key)) add(Criteria.where(field).is(value(key))); }
        void number(String key, String field, long min, long max) { number(key, field, min, max, Comparison.EQ); }
        void number(String key, String field, long min, long max, Comparison operator) {
            if (!has(key)) return; long n = longValue(key, min, max); var c = Criteria.where(field);
            switch (operator) { case GTE -> c.gte(n); case LTE -> c.lte(n); default -> c.is(n); } add(c);
        }
        long longValue(String key) { return longValue(key, Long.MIN_VALUE, Long.MAX_VALUE); }
        long longValue(String key, long min, long max) {
            try { long n = Long.parseLong(value(key)); if (n < min || n > max) throw bad("Valor inválido para " + key + "."); return n; }
            catch (NumberFormatException ex) { throw bad("Informe um número válido para " + key + "."); }
        }
        boolean booleanValue(String key) { if (value(key).equals("true")) return true; if (value(key).equals("false")) return false; throw bad("Valor inválido para " + key + "."); }
        int page() { long n = has("page") ? longValue("page", 0, 100000) : 0; return (int)n; }
        int size() { long n = has("size") ? longValue("size", 1, 100) : 12; return (int)n; }
    }
}
