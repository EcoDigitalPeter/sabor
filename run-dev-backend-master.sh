#!/usr/bin/env bash
export JAVA_HOME="C:/Program Files/Java/jdk-17"
export PATH="C:/Program Files/Java/jdk-17/bin:$PATH"
export OPENAI_API_KEY="$(cat "D:/Users/M001419/AppData/Local/Temp/claude/D--aps-sabor/b1f5dde9-fbb8-422a-99ef-497db2dd18d6/scratchpad/openai_key.txt")"
export SUPABASE_JWT_ISSUER="https://fdbgtfafynvteakamkuf.supabase.co/auth/v1"
export SUPABASE_JWKS_URI="https://fdbgtfafynvteakamkuf.supabase.co/auth/v1/.well-known/jwks.json"
cd "D:/aps/sabor/ottimizo"
mvn spring-boot:run -Dspring-boot.run.profiles=dev
