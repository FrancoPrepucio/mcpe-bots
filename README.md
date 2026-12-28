# MCPE Bots para Termux

El mismo programa permite iniciar bots de Minecraft PE 0.15.10 y comprobar la disponibilidad de una página HTTP o HTTPS. Usa destinos en los que tengas permiso para hacer pruebas.

## Abrir el panel

Desde la carpeta del proyecto ejecuta

```sh
sh iniciar.sh --panel
```

Abre [http://127.0.0.1:8787](http://127.0.0.1:8787) en el navegador del mismo teléfono. Puedes elegir otro puerto con `sh iniciar.sh --panel 8788`. El panel escucha en la dirección local del teléfono. No lo publiques mediante un túnel o un proxy.

Elige **Minecraft** o **Página web**. Solo hay una sesión activa por panel. El registro muestra el tiempo transcurrido desde el inicio de la sesión. La actividad sigue en Termux si cierras la pestaña. **Detener sesión** cancela el trabajo. **Ctrl+C** en Termux también apaga el panel. El seguimiento depende de que Android mantenga el proceso de Termux activo. Una solicitud en curso puede tardar unos segundos en cerrarse.

## Minecraft

El panel viene configurado para `OasisMC.ddns.net:19134` y permite elegir de 1 a 7 bots. Empieza con uno si estás comprobando un servidor nuevo. Los bots entran de uno en uno, con un segundo de separación. El contador de entradas solo aumenta al recibir la confirmación de aparición en el mundo. Puedes cambiar de modo entre quieto, caminar y girar durante una sesión.

| Comando en Termux | Resultado |
| --- | --- |
| `sh iniciar.sh` | Menú para Minecraft, páginas web y panel local |
| `sh iniciar.sh --prueba` | Un bot quieto en OasisMC. Sale cinco segundos después de aparecer |
| `sh iniciar.sh --prueba 127.0.0.1:19132` | La misma comprobación en un servidor local |
| `sh iniciar.sh OasisMC.ddns.net:19134 7 quieto` | Mantiene la sesión hasta cerrar o perder conexión |
| `sh iniciar.sh --separado --prueba 127.0.0.1:19132` | Prueba el canal de juego separado |
| `sh iniciar.sh --prueba-local` | Ejecuta las pruebas HTTP y RakNet con servidores locales temporales |

El modo normal usa RakNet 6, el protocolo de juego 84 y la [cookie de RakNet](https://wiki.bedrock.dev/servers/raknet.html) cuando el servidor la pide. El cliente usa perfiles locales. No proporciona autenticación Xbox ni inicia sesión en plugins con contraseña.

**Compatibilidad comprobada**

- En OasisMC con Genisys entraron siete bots en la prueba original. Conserva el canal normal.
- En [Nukkit para MCPE 0.15.10](https://github.com/CloudburstMC/Nukkit/tree/4dd6d86f8fe8979ccb33b09662acc7a38d543b91) se comprobó la entrada al mundo y el cambio de movimiento con el panel.
- Con [PocketMine-MP de protocolo 84](https://github.com/pmmp/PocketMine-MP/tree/2fba1073ddf4965eb5d2bbbbbfb4a5c5f9377db3) se comprobaron las clases de red, la lectura del inicio de sesión y la solicitud de chunks en una prueba local con una partida simulada.
- En [PocketRust, adaptación de Kyoto v4.0](https://github.com/realname12345619-hash/pocketrust1/tree/013a7b7f1494f957c27a3e60dbcd513444a87a52) la opción **Compatibilidad → Usar canal de juego separado** permite que el servidor reciba el inicio de sesión y devuelva el inicio de partida. Esa adaptación no envía la confirmación de aparición. Kyoto PHP original sigue pendiente de verificar.

Otros motores deben aceptar clientes MCPE 0.15.10. Las versiones modernas que requieren otro protocolo no son compatibles.

## Página web

Escribe la URL completa, incluido `https://` o `http://`. Con **Cambiar objetivo** puedes editarla antes de iniciar. Si hay una sesión web activa, elige **Detener y editar**. Revisa la dirección y pulsa el botón de inicio. La nueva prueba no se inicia sola.

```sh
sh iniciar.sh --web 'https://ejemplo.com/ruta' 2
sh iniciar.sh --vigilar 'https://ejemplo.com/ruta'
```

- **Visitas** realiza de 1 a 7 solicitudes GET en orden, con 1,5 segundos entre ellas. Muestra el código HTTP, los milisegundos hasta recibir las cabeceras finales y el título si está en los primeros 256 KiB de HTML. Un resultado 2xx cuenta como correcto. Las visitas siguen hasta cinco redirecciones HTTP y rechazan pasar de HTTPS a HTTP. No ejecutan JavaScript, hacen clic ni envían formularios.
- **Seguimiento** hace una solicitud por ciclo y espera cinco minutos después de una comprobación correcta. Los fallos de red aumentan la pausa a 10, 20, 40 y hasta 60 minutos. Una respuesta 503 puede indicar una espera mayor. Un bloqueo, una petición de autenticación, un [límite HTTP 429](https://developer.mozilla.org/en-US/docs/Web/HTTP/Reference/Status/429) o una redirección inválida detienen el seguimiento. Si un sitio pide esperar más de un día, el seguimiento se detiene.
- Si usas el menú de Termux, entra en **2** y escribe otra dirección para cambiar de página. Escribe **V** en la cantidad para activar el seguimiento. Evita poner contraseñas o secretos en las URL.

## Instalación

Se necesita OpenJDK 17. El ZIP incluye la biblioteca RakNet compilada con el parche y las clases de la aplicación. Si falta la biblioteca o cambia el parche, el lanzador usa Git para descargar la revisión fijada de RakNetLib y recompilarla. En Termux puedes instalar estas dependencias con `pkg install openjdk-17 git`. Conserva la carpeta oculta `.build` para trabajar sin volver a descargar la biblioteca.
