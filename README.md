# Mythos — Greek Mythology Encyclopedia

Aplicação da Parte 2 de Banco de Dados II. O backend e a aplicação publicada usam MongoDB; a rotina de migração lê a base PostgreSQL/Neon de origem e carrega os documentos no MongoDB Atlas.

## Grupo

- Gustavo Henrique Abelio Pinheiro
- Gustavo Salmazo da Silva
- Henrique Luiz Muniz Silva
- João Carlos Proença Neto
- Maria Fernanda Perez
- Pietro Ferreira Franca

## Tecnologias

- Backend: Java 21, Spring Boot e MongoDB.
- Frontend: React, TypeScript e Vite.
- Banco hospedado: MongoDB Atlas.
- Execução local: Docker Compose.

## Executar a aplicação

1. Copie `backend/demo/.env.example` para `backend/demo/.env` e informe a URI do MongoDB e o banco `mythos_part2`.
2. Na raiz do repositório, execute:

```bash
docker compose up --build
```

Frontend: `http://localhost:3000`. API: `http://localhost:8080/api`; `/api/health` verifica a conexão com o banco.

## Migração dos dados

O arquivo `part2/migration/migrate_postgres_to_mongo.py` faz a carga inicial da Neon para o Atlas. Ele combina 27 tabelas (310 linhas) em 144 documentos raiz distribuídos em nove coleções: `seres`, `aventuras`, `artefatos`, `locais`, `poderes`, `maldicoes`, `materiais`, `oraculos` e `profecias`. O código SQL/JDBC existe apenas no ETL de origem; o backend em execução usa MongoDB.

O ETL lê `part2/migration/.env`, que deve ser preenchido localmente e não enviado ao Git. Para prévia e carga, execute na pasta `part2/migration`:

```bash
python -m pip install -r requirements.txt
python migrate_postgres_to_mongo.py --export-dir exportados
python migrate_postgres_to_mongo.py --apply
```

`--export-dir` gera uma prévia JSON. `--apply` cria os índices e grava os documentos por upsert no banco indicado por `MONGODB_URI` e `MONGODB_DATABASE`; ele não apaga documentos.

## API

- `GET /api/health`, `/api/summary`, `/api/options`
- `GET /api/beings`, `/api/beings/{id}`
- `GET /api/adventures`, `/api/adventures/{id}`
- `GET /api/artifacts`, `/api/artifacts/{id}`
- `POST /api/beings`, `/api/adventures`, `/api/artifacts`
- `POST /api/beings/{id}/powers` e `/api/beings/{id}/curses`

## Aplicação publicada

- Frontend: https://trabalho-mitologia.vercel.app/
- Backend: https://mitologia-trabalho.onrender.com
- Health check: https://mitologia-trabalho.onrender.com/api/health
- Repositório: https://github.com/Gugax7/Database2Work1
