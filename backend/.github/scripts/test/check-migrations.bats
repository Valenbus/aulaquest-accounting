#!/usr/bin/env bats
# Prueba check-migrations.sh contra un repo git descartable, nunca contra el repo real.
# Correr con: bats .github/scripts/test/check-migrations.bats

setup() {
    SCRIPT="$(cd "$BATS_TEST_DIRNAME/.." && pwd)/check-migrations.sh"
    REPO="$BATS_TEST_TMPDIR/repo"
    mkdir -p "$REPO/src/main/resources/db/migration"
    cd "$REPO" || exit 1
    git init --quiet
    git checkout --quiet -b base
    echo "-- example" > src/main/resources/db/migration/V1__create_example.sql
    echo "-- example" > src/main/resources/db/migration/V20260925122321__example.sql
    git add .
    git -c user.name=test -c user.email=test@example.com commit --quiet -m base
    git checkout --quiet -b work
}

add_migration() {
    echo "${2:--- example}" > "src/main/resources/db/migration/$1"
    git add "src/main/resources/db/migration/$1"
    git -c user.name=test -c user.email=test@example.com commit --quiet -m "add $1"
}

@test "1: rama sin cambios en migraciones sale 0" {
    run bash "$SCRIPT" base
    [ "$status" -eq 0 ]
}

@test "2: migracion valida sale 0" {
    add_migration "V20260926100000__add_example.sql"
    run bash "$SCRIPT" base
    [ "$status" -eq 0 ]
}

@test "3: version corta falla S1" {
    add_migration "V13__add_example.sql"
    run bash "$SCRIPT" base
    [ "$status" -eq 1 ]
    [[ "$output" == *"[S1]"* ]]
}

@test "4: mayusculas en la descripcion falla S1" {
    add_migration "V20260926100000__AddExample.sql"
    run bash "$SCRIPT" base
    [ "$status" -eq 1 ]
    [[ "$output" == *"[S1]"* ]]
}

@test "5: modificar una migracion mergeada falla S2" {
    echo "-- modificado" >> src/main/resources/db/migration/V1__create_example.sql
    git add src/main/resources/db/migration/V1__create_example.sql
    git -c user.name=test -c user.email=test@example.com commit --quiet -m "modifica V1"
    run bash "$SCRIPT" base
    [ "$status" -eq 1 ]
    [[ "$output" == *"[S2]"* ]]
}

@test "6: version menor que la maxima de la base falla S3" {
    add_migration "V20260101000000__old.sql"
    run bash "$SCRIPT" base
    [ "$status" -eq 1 ]
    [[ "$output" == *"[S3]"* ]]
}

@test "7: UPDATE sobre coins_ledgers falla S4" {
    add_migration "V20260926100000__fix_coins.sql" "UPDATE coins_ledgers SET amount = 0;"
    run bash "$SCRIPT" base
    [ "$status" -eq 1 ]
    [[ "$output" == *"[S4]"* ]]
}

@test "8: trigger AFTER UPDATE ON coins_ledgers no falla S4" {
    add_migration "V20260926100000__add_trigger.sql" "CREATE TRIGGER x AFTER UPDATE ON coins_ledgers FOR EACH ROW BEGIN END;"
    run bash "$SCRIPT" base
    [[ "$output" != *"[S4]"* ]]
}

@test "9: varias violaciones juntas se listan todas" {
    add_migration "V13__one.sql"
    echo "-- modificado" >> src/main/resources/db/migration/V1__create_example.sql
    git add src/main/resources/db/migration/V1__create_example.sql
    git -c user.name=test -c user.email=test@example.com commit --quiet -m "modifica V1"
    add_migration "V20260926100000__fix_coins.sql" "DELETE FROM coins_ledgers WHERE 1=1;"
    run bash "$SCRIPT" base
    [ "$status" -eq 1 ]
    [[ "$output" == *"[S1]"* ]]
    [[ "$output" == *"[S2]"* ]]
    [[ "$output" == *"[S4]"* ]]
}

@test "10: migracion invalida sin commitear (untracked) falla S1" {
    echo "-- example" > src/main/resources/db/migration/V13__bad.sql
    run bash "$SCRIPT" base
    [ "$status" -eq 1 ]
    [[ "$output" == *"[S1]"* ]]
}

@test "11: migracion invalida staged falla S1 y S4" {
    echo "UPDATE coins_ledgers SET amount = 0;" > src/main/resources/db/migration/V13__bad.sql
    git add src/main/resources/db/migration/V13__bad.sql
    run bash "$SCRIPT" base
    [ "$status" -eq 1 ]
    [[ "$output" == *"[S1]"* ]]
    echo "UPDATE coins_ledgers SET amount = 0;" > src/main/resources/db/migration/V20260926100000__fix.sql
    git add src/main/resources/db/migration/V20260926100000__fix.sql
    run bash "$SCRIPT" base
    [[ "$output" == *"[S4]"* ]]
}

@test "12: editar sin commitear una migracion mergeada falla S2" {
    echo "-- modificado" >> src/main/resources/db/migration/V1__create_example.sql
    run bash "$SCRIPT" base
    [ "$status" -eq 1 ]
    [[ "$output" == *"[S2]"* ]]
}

@test "13: ref base inexistente sale con error, no con 0" {
    run bash "$SCRIPT" no-existe
    [ "$status" -eq 2 ]
}

@test "14: corrido desde un subdirectorio detecta igual" {
    add_migration "V13__add_example.sql"
    cd src/main
    run bash "$SCRIPT" base
    [ "$status" -eq 1 ]
    [[ "$output" == *"[S1]"* ]]
}

@test "15: migraciones que la base agrego despues no cuentan como borradas" {
    git checkout --quiet base
    add_migration "V20260930100000__base_later.sql"
    git checkout --quiet work
    add_migration "V20261001100000__work.sql"
    run bash "$SCRIPT" base
    [ "$status" -eq 0 ]
}

@test "16: S4 detecta el ledger con schema, en otra linea y con alias" {
    add_migration "V20260926100001__a.sql" "UPDATE accounting.coins_ledgers SET amount = 0;"
    add_migration "V20260926100002__b.sql" "$(printf 'DELETE FROM\n    lives_ledgers\nWHERE 1 = 1;')"
    add_migration "V20260926100003__c.sql" "DELETE cl FROM coins_ledgers cl WHERE cl.amount = 0;"
    add_migration "V20260926100004__d.sql" "TRUNCATE TABLE \`lives_ledgers\`;"
    run bash "$SCRIPT" base
    [ "$status" -eq 1 ]
    [ "$(grep -c '\[S4\]' <<< "$output")" -eq 4 ]
}

@test "17: S4 ignora los comentarios y los triggers" {
    add_migration "V20260926100001__a.sql" "$(printf -- '-- never UPDATE coins_ledgers\n/* DELETE FROM lives_ledgers */\n# TRUNCATE coins_ledgers\nSELECT 1;')"
    add_migration "V20260926100002__b.sql" "CREATE TRIGGER x AFTER DELETE ON lives_ledgers FOR EACH ROW BEGIN INSERT INTO y SELECT id FROM coins_ledgers; END;"
    run bash "$SCRIPT" base
    [ "$status" -eq 0 ]
}

@test "18: un nombre invalido igual pasa por S3 y S4" {
    add_migration "V13__bad.sql" "UPDATE coins_ledgers SET amount = 0;"
    run bash "$SCRIPT" base
    [ "$status" -eq 1 ]
    [[ "$output" == *"[S1]"* ]]
    [[ "$output" == *"[S3]"* ]]
    [[ "$output" == *"[S4]"* ]]
}

@test "19: con <ref> mira esa ref y no el working tree" {
    git checkout --quiet -b other
    add_migration "V13__bad.sql"
    other_sha="$(git rev-parse HEAD)"
    git checkout --quiet work
    echo "-- example" > src/main/resources/db/migration/V14__untracked.sql
    run bash "$SCRIPT" base "$other_sha"
    [ "$status" -eq 1 ]
    [[ "$output" == *"V13__bad.sql"* ]]
    [[ "$output" != *"V14__untracked.sql"* ]]
}

@test "20: S4 con <ref> lee lo commiteado, no el working tree" {
    add_migration "V20260926100000__fix.sql" "UPDATE coins_ledgers SET amount = 0;"
    echo "SELECT 1;" > src/main/resources/db/migration/V20260926100000__fix.sql
    run bash "$SCRIPT" base work
    [ "$status" -eq 1 ]
    [[ "$output" == *"[S4]"* ]]
}

@test "21: el hook revisa cada ref que se pushea, no el HEAD" {
    HOOK="$(cd "$BATS_TEST_DIRNAME/../../.." && pwd)/.githooks/pre-push"
    mkdir -p .github/scripts
    cp "$SCRIPT" .github/scripts/check-migrations.sh
    git update-ref refs/remotes/origin/develop base
    git checkout --quiet -b bad
    add_migration "V13__bad.sql"
    bad_sha="$(git rev-parse HEAD)"
    git checkout --quiet work
    zero="0000000000000000000000000000000000000000"
    run bash "$HOOK" origin url <<< "refs/heads/bad $bad_sha refs/heads/bad $zero"
    [ "$status" -eq 1 ]
    [[ "$output" == *"[S1]"* ]]
    run bash "$HOOK" origin url <<< "refs/heads/work $(git rev-parse work) refs/heads/work $zero"
    [ "$status" -eq 0 ]
}
