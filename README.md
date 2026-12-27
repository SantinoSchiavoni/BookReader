# Estantes 📚

Lector de EPUB y PDF para Android, con los libros ordenados en bibliotecas. Pensado para tablets viejas y con pocos recursos.

<p>
  <img src="docs/capturas/1-estantes.png" width="49%" alt="Los estantes de día">
  <img src="docs/capturas/2-estantes-noche.png" width="49%" alt="Los estantes con luz cálida">
</p>

## Cuál es la gracia

Nació para una Huawei MediaPad T3 10 (Android 7.0, 2 GB de RAM, Snapdragon 425) en la que abrir un libro con la app de Kindle tardaba entre 30 y 35 segundos. Con Estantes, en sus primeras pruebas en la misma tablet, bajó a unos 10.

- **Tus libros se ven como en una biblioteca**, separados por estante, con el lomo del color de la tapa.
- **Se cargan por WiFi** desde la compu, sin cable.
- **Es liviana:** el APK pesa unos 160 KB.
- **Sin cuentas ni nube:** los libros quedan en tu tablet.

## Qué hace

**Biblioteca**
- Estantes propios: crear, renombrar, ordenar y borrar.
- Búsqueda por título o autor y distintos órdenes.
- Foto de portada opcional para cada libro.
- El libro que estás leyendo aparece de frente, y una línea marca cuánto llevás.
- Modo de luz cálida.

**Lector**
- Temas Día, Papel y Noche, y control de brillo.
- Recuerda dónde quedaste.
- Marcadores, subrayados y notas.
- EPUB: tamaño de letra e índice.
- PDF: ajuste al ancho o página entera y recorte de márgenes.

**Copia de seguridad** de libros, estantes, portadas, marcas y notas, desde el navegador.

<p>
  <img src="docs/capturas/3-lectura-papel.png" width="49%" alt="Lectura en modo Papel">
  <img src="docs/capturas/4-menu-lector.png" width="49%" alt="Menú del lector">
</p>

![Vista horizontal](docs/capturas/5-horizontal.png)

## Instalación

Necesitás Android 7.0 o superior.

1. Descargá el APK desde la sección **Releases** de este repositorio.
2. Abrilo en la tablet. Android te va a pedir que habilites la instalación desde **orígenes desconocidos**.
3. Si se queda clavado en «Instalando», activá el **modo avión** y probá de nuevo.

## Cómo se usa

### Subir libros
1. Conectá la tablet y la compu a la misma red WiFi.
2. En la tablet, tocá **+** → **Subir libros por WiFi**.
3. En la compu, abrí en el navegador la dirección que muestra la tablet e ingresá el PIN.
4. Elegí el estante y subí los EPUB o PDF. Después de cada uno podés agregarle una foto de portada.

Dejá abierta la pantalla de WiFi mientras subís: al salir, el servidor se apaga.

También podés usar **+** → **Elegir archivo** con un libro que ya esté en la tablet.

### Leer
| Acción | Qué hace |
|---|---|
| Tocar a la derecha o deslizar | Página siguiente |
| Tocar a la izquierda | Página anterior |
| Tocar en el centro | Abre el menú |
| Mantener apretada una palabra (EPUB) | Subrayar o anotar |
| Botón **Resaltar** | Modo para marcar texto |

### Organizar
- Mantené apretado un **libro** para moverlo, renombrarlo, cambiarle la portada o borrarlo.
- Mantené apretado un **estante** para renombrarlo, ordenar los estantes o crear uno nuevo.

## Compilarla

Requisitos: JDK 17 y Android SDK con la plataforma 35 (configurado en `ANDROID_HOME` o en `local.properties`).

```bash
./gradlew :app:testDebugUnitTest
./gradlew :app:assembleRelease
```

El APK queda en `app/build/outputs/apk/release/`. Se firma con la clave de debug de tu máquina: para actualizar una instalación sin desinstalarla, tenés que compilar siempre con la misma clave.

## Detalles técnicos

- Kotlin sobre el framework de Android, sin AndroidX ni librerías de terceros en la app (JUnit solo para pruebas).
- PDF con `PdfRenderer`; EPUB en un `WebView` que bloquea los scripts del libro y los pedidos a la red.
- SQLite para la biblioteca, los marcadores y las notas.
- Servidor HTTP propio dentro de la app para subir libros.
- En memoria se mantiene un capítulo del EPUB, o la página actual del PDF y la siguiente, y las portadas en miniatura.

## Limitaciones

- El servidor de carga usa HTTP sin cifrar, protegido con un PIN: usalo en una red de confianza, no en un WiFi público.
- Hasta 200 MB por libro.
- No abre libros con DRM, como los comprados en la tienda de Kindle.
- Al rotar un EPUB, la posición puede moverse alrededor de una página.

---

Hecha con [Claude Code](https://claude.com/claude-code). Las capturas usan una biblioteca de muestra.
