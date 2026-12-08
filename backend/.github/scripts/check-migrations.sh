#!/usr/bin/env bash
# Chequea las migraciones que agrega una rama contra las reglas de migraciones-flyway:
# nombre con timestamp, ninguna migracion ya mergeada se edita ni se borra, la version
# nueva es mayor que la maxima de la base, y ningun UPDATE/DELETE/TRUNCATE sobre los
# ledgers. Uso: check-migrations.sh <ref-base> [<ref>] (por ejemplo origin/develop).
# Sin <ref> mira lo commiteado, lo staged y lo que todavia no esta en git: se puede
# correr antes de commitear. Con <ref> mira solo lo commiteado en esa ref (lo usa el
# hook de pre-push con cada ref que se pushea).
set -euo pipefail

# Fuerza colación ASCII: en varios locales [a-z] matchea tambien mayusculas
# (el orden de colacion no es estrictamente a..z), lo que dejaria pasar nombres
# invalidos sin que [S1] lo note.
export LC_ALL=C

if [ "$#" -lt 1 ] || [ "$#" -gt 2 ]; then
    echo "Uso: $0 <ref-base> [<ref>]" >&2
    exit 2
fi

base_ref="$1"
head_ref="${2:-}"

for ref in "$base_ref" "$head_ref"; do
    [ -z "$ref" ] && continue
    if ! git rev-parse --verify --quiet "$ref^{commit}" > /dev/null; then
        echo "check-migrations: la ref '$ref' no existe (falta git fetch?)" >&2
        exit 2
    fi
done

# Las rutas de abajo son relativas a la raiz del repo.
cd "$(git rev-parse --show-toplevel)"
migration_dir="src/main/resources/db/migration/"
name_regex='^V[0-9]{14}__[a-z0-9]+(_[a-z0-9]+)*\.sql$'

# S4 en perl, sobre el archivo entero: saca los comentarios, junta las lineas y
# pasa a minusculas antes de buscar, asi no importa en que linea quede la tabla,
# si lleva el schema adelante o si la sentencia usa alias. Un trigger como
# AFTER UPDATE ON coins_ledgers no matchea: entre UPDATE y la tabla esta ON.
# Sale 1 si encuentra un UPDATE, DELETE o TRUNCATE sobre un ledger.
read -r -d '' ledger_check << 'PERL' || true
local $/;
my $sql = <STDIN>;
$sql =~ s{/\*.*?\*/}{ }gs;
$sql =~ s{(?:--(?=\s|\z)|#)[^\n]*}{ }gm;
$sql = lc $sql;
$sql =~ s/\s+/ /g;
my $q = "\x60?";
my $ledger = qr/(?:$q\w+$q ?\. ?)?$q(?:coins|lives)_ledgers$q(?!\w)/;
my $alias = qr/$q\w+$q(?: ?\. ?\*)?/;
exit 1 if $sql =~ /\bupdate (?:(?:low_priority|ignore) )*$ledger/;
exit 1 if $sql =~ /\bdelete (?:(?:low_priority|quick|ignore) )*(?:$alias(?: ?, ?$alias)* )?from $ledger/;
exit 1 if $sql =~ /\btruncate (?:table )?$ledger/;
exit 0;
PERL

violations=()

max_base_version() {
    local max=0
    local files file version
    files="$(git ls-tree --name-only "$base_ref" -- "$migration_dir")"
    while IFS= read -r file; do
        [ -z "$file" ] && continue
        file="$(basename "$file")"
        version="${file#V}"
        version="${version%%__*}"
        if [[ "$version" =~ ^[0-9]+$ ]] && [ "$version" -gt "$max" ]; then
            max="$version"
        fi
    done <<< "$files"
    echo "$max"
}

# Contenido que se va a migrar: el commiteado en <ref>, o el del working tree.
file_content() {
    if [ -n "$head_ref" ]; then
        git show "$head_ref:$1"
    else
        cat "$1"
    fi
}

check_added_file() {
    local file="$1"
    local base="$2"
    local name version content
    name="$(basename "$file")"

    # Sin return: un nombre invalido igual pasa por S3 y S4, para listar todo junto.
    if [[ ! "$name" =~ $name_regex ]]; then
        violations+=("[S1] $name: el nombre no sigue V<timestamp de 14 digitos>__desc.sql")
    fi

    if [[ "$name" =~ ^V([0-9]+)__ ]]; then
        version="${BASH_REMATCH[1]}"
        if [ "$version" -le "$base" ]; then
            violations+=("[S3] $name: version $version no es mayor que la maxima de la base ($base)")
        fi
    fi

    content="$(file_content "$file")"
    if ! perl -e "$ledger_check" <<< "$content"; then
        violations+=("[S4] $name: tiene UPDATE, DELETE o TRUNCATE sobre coins_ledgers o lives_ledgers")
    fi
}

main() {
    local max_base fork_point changes untracked file
    max_base="$(max_base_version)"
    # Contra el punto donde la rama salio de la base, no contra la base: lo que
    # la base agrego despues no es un cambio de esta rama.
    if [ -n "$head_ref" ]; then
        fork_point="$(git merge-base "$base_ref" "$head_ref")"
        changes="$(git diff --name-status --no-renames "$fork_point" "$head_ref" -- "$migration_dir")"
        untracked=""
    else
        fork_point="$(git merge-base "$base_ref" HEAD)"
        # Sin HEAD: compara contra el working tree, asi entra lo staged y lo que
        # todavia no se commiteo. Lo untracked no sale en git diff, va aparte.
        changes="$(git diff --name-status --no-renames "$fork_point" -- "$migration_dir")"
        untracked="$(git ls-files --others --exclude-standard -- "$migration_dir")"
    fi

    while IFS=$'\t' read -r status file; do
        [ -z "$status" ] && continue
        case "$status" in
            A)
                check_added_file "$file" "$max_base"
                ;;
            M|D)
                violations+=("[S2] $(basename "$file"): una migracion ya mergeada no se modifica ni se borra")
                ;;
            *)
                violations+=("[S2] $(basename "$file"): cambio de tipo $status no soportado sobre una migracion existente")
                ;;
        esac
    done <<< "$changes"

    while IFS= read -r file; do
        [ -z "$file" ] && continue
        check_added_file "$file" "$max_base"
    done <<< "$untracked"

    if [ "${#violations[@]}" -eq 0 ]; then
        exit 0
    fi

    printf '%s\n' "${violations[@]}"
    exit 1
}

main
