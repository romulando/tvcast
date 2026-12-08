#!/usr/bin/env bash
# Compila e publica uma release no GitHub. Os apps instalados se atualizam sozinhos ao abrir.
# Antes: aumente name e code em version.properties.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")" && pwd)"
cd "$ROOT"
VERSION="$(sed -n 's/^name=//p' version.properties | tr -d '\r')"
TAG="v$VERSION"

if git rev-parse "$TAG" >/dev/null 2>&1; then
  echo "A tag $TAG já existe. Aumente a versão em version.properties." >&2
  exit 1
fi
if [ -n "$(git status --porcelain)" ]; then
  echo "Há mudanças sem commit. Faça o commit antes de publicar." >&2
  exit 1
fi

bash build.sh
git tag "$TAG"
git push origin HEAD "$TAG"
NOTES="${1:-TV Cast $VERSION}"
gh release create "$TAG" TVCast.apk --title "TV Cast $VERSION" --notes "$NOTES"
echo "Publicado: $TAG"
