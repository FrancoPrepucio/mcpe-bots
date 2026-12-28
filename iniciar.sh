#!/bin/sh
set -eu

if [ "${1:-}" = "--help" ]; then
    echo "Menú de Minecraft y páginas web: sh iniciar.sh"
    echo "Panel en este teléfono: sh iniciar.sh --panel [PUERTO] (por defecto 8787)"
    echo "Web: sh iniciar.sh --web https://ejemplo.com [VISITAS] (1 a 7, en orden)"
    echo "Seguimiento web: sh iniciar.sh --vigilar URL (cada 5 minutos)"
    echo "Pruebas locales sin servidor externo: sh iniciar.sh --prueba-local"
    echo "Minecraft PE 0.15.10: canal normal o --separado antes de los demás argumentos"
    echo "Probar la entrada de un bot: sh iniciar.sh --prueba [SERVIDOR:PUERTO]"
    echo "Uso: sh iniciar.sh SERVIDOR [PUERTO] [CANTIDAD] [MODO]"
    echo "También: sh iniciar.sh SERVIDOR:PUERTO [CANTIDAD] [MODO]"
    echo "Ejemplo: sh iniciar.sh OasisMC.ddns.net:19134 2 caminar"
    echo "Por defecto: puerto 19134 para OasisMC, 19132 para otros, 2 bots y modo caminar."
    echo "Modos: caminar, girar, quieto."
    exit 0
fi

if [ "$#" -gt 5 ]; then
    echo "Uso: sh iniciar.sh SERVIDOR [PUERTO] [CANTIDAD] [MODO]" >&2
    exit 2
fi

verificar_programa() {
    if ! command -v "$1" >/dev/null 2>&1; then
        echo "Falta $1. En Termux, instala las dependencias con: pkg install openjdk-17 git" >&2
        exit 1
    fi
}

verificar_programa java

cd "$(dirname "$0")"
revision=8f2fb68185d6efbaf48675a881385877e1bf6b87
build="$PWD/.build"
parche="$PWD/raknet-cookie.patch"
biblioteca="$build/RakNetLib-$revision-cookie.jar"
mkdir -p "$build"

recompilar=false
for fuente in McpeBots Panel WebBots; do
    if [ ! -f "$build/$fuente.class" ] || [ "$fuente.java" -nt "$build/$fuente.class" ]; then
        recompilar=true
    fi
done
if [ ! -f "$biblioteca" ] || [ "$parche" -nt "$biblioteca" ] || [ "$recompilar" = true ]; then
    verificar_programa javac
    temporal=$(mktemp -d "$build/compilar.XXXXXXXX")
    trap 'rm -rf "$temporal"' EXIT
    trap 'exit 130' INT
    trap 'exit 143' TERM

    if [ ! -f "$biblioteca" ] || [ "$parche" -nt "$biblioteca" ]; then
        verificar_programa git
        verificar_programa jar
        git init -q "$temporal/RakNetLib"
        git -C "$temporal/RakNetLib" fetch -q --depth 1 https://github.com/servid124-ux/RakNetLib.git "$revision"
        git -C "$temporal/RakNetLib" checkout -q --detach FETCH_HEAD
        (
            cd "$temporal/RakNetLib"
            git apply "$parche"
            # El cliente UDP usa sockets de Java. Netty es opcional en el servidor.
            find src/main/java -name '*.java' ! -name NettyTransport.java > fuentes.txt
            mkdir clases
            javac -encoding UTF-8 -d clases @fuentes.txt
            jar --create --file biblioteca.jar -C clases .
        )
        mv "$temporal/RakNetLib/biblioteca.jar" "$biblioteca"
    fi

    javac -encoding UTF-8 -d "$temporal" -cp "$biblioteca" McpeBots.java WebBots.java Panel.java
    mv "$temporal"/*.class "$build/"
    rm -rf "$temporal"
    trap - EXIT INT TERM
fi

if [ "${1:-}" = "--prueba-local" ]; then
    verificar_programa javac
    javac -encoding UTF-8 -cp "$build:$biblioteca" -d "$build" tests/Pruebas.java
    exec java -cp "$build:$biblioteca" Pruebas
fi

exec java -cp "$build:$biblioteca" McpeBots "$@"
