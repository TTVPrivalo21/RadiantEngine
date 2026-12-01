#!/usr/bin/env bash
# Validates every YAML resource of RadiantEngine offline with Bukkit's own YamlConfiguration (the same parser the
# server uses): syntax, duplicated keys, tabs, anchors / aliases. plugin.yml is checked with the version filled in.
# Usage: ./validate-yaml.sh            (exit code 0 = everything valid)
set -euo pipefail
cd "$(dirname "$0")"

M2="${HOME}/.m2/repository"
latest() { ls -d "$M2/$1"/*/ 2>/dev/null | sort -V | tail -1; }
pick() { local dir; dir="$(latest "$1")"; [ -n "$dir" ] && ls "$dir"*.jar 2>/dev/null | grep -v -E '(sources|javadoc)\.jar$' | head -1; }

DEPS=("io/papermc/paper/paper-api" "org/yaml/snakeyaml" "com/google/guava/guava" "com/google/code/gson/gson"
      "net/md-5/bungeecord-chat" "org/jetbrains/annotations" "net/kyori/adventure-api" "net/kyori/adventure-key"
      "net/kyori/examination-api")
SEP=":"; to_native() { printf '%s' "$1"; }
if command -v cygpath >/dev/null 2>&1; then SEP=";"; to_native() { cygpath -w "$1"; }; fi
CP=""
for dep in "${DEPS[@]}"; do
  jar="$(pick "$dep" || true)"
  if [ -n "${jar:-}" ]; then CP+="$(to_native "$jar")${SEP}"; fi
done

VERSION="$(sed -n '0,/<version>/s/.*<version>\([^<]*\)<\/version>.*/\1/p' pom.xml | head -1)"
WORK="target/yaml-validator"
rm -rf "$WORK" && mkdir -p "$WORK/classes" "$WORK/files"
cp src/main/resources/*.yml "$WORK/files/"
sed -i "s|\${project.version}|${VERSION}|g; s|\${project.description}|RadiantEngine|g" "$WORK/files/plugin.yml"

cat > "$WORK/ValidateYaml.java" <<'JAVA'
import org.bukkit.configuration.file.YamlConfiguration;
import java.io.File;
import java.util.Arrays;

public class ValidateYaml {
    public static void main(String[] args) {
        File[] files = new File(args[0]).listFiles((d, n) -> n.endsWith(".yml"));
        int errors = 0;
        Arrays.sort(files);
        for (File f : files) {
            try {
                YamlConfiguration y = new YamlConfiguration();
                y.load(f);
                System.out.println("  OK    " + f.getName() + " (" + y.getKeys(true).size() + " claves)");
            } catch (Exception e) {
                errors++;
                System.out.println("  ERROR " + f.getName() + ": " + e.getMessage());
            }
        }
        System.out.println(errors == 0 ? "YAML OK (" + files.length + " archivos)" : "YAML con " + errors + " error(es)");
        System.exit(errors == 0 ? 0 : 1);
    }
}
JAVA

SRC="$WORK/ValidateYaml.java"; OUT="$WORK/classes"; FILES="$WORK/files"
if command -v cygpath >/dev/null 2>&1; then SRC="$(cygpath -w "$SRC")"; OUT="$(cygpath -w "$OUT")"; FILES="$(cygpath -w "$FILES")"; fi
javac -proc:none -encoding UTF-8 -cp "$CP" -d "$OUT" "$SRC"
set +e
java -cp "${CP}${OUT}" ValidateYaml "$FILES"
STATUS=$?
set -e
rm -rf "$WORK"
exit $STATUS
