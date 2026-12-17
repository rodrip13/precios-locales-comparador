# Upload Preset de Cloudinary — configuración requerida

La app sube las fotos de producto a Cloudinary con una subida **unsigned**
(preset `CLOUDINARY_UPLOAD_PRESET`, embebido en el APK). Este documento
describe cómo tiene que estar configurado ese preset en la consola de
Cloudinary.

> **El preset es la barrera de seguridad, no el código de la app.**
> En una subida unsigned, Cloudinary **ignora en silencio** cualquier
> parámetro que no esté en su lista de parámetros permitidos. Eso incluye
> `allowed_formats`, `max_file_size` y las transformaciones de entrada: mandarlos
> desde la app no hace nada. Lo único que la app puede validar por su cuenta es
> el tamaño del archivo (ver abajo).

## Por qué importa

El nombre del preset viaja dentro del APK: cualquiera que instale la app puede
leerlo y subir archivos a la cuenta de Cloudinary directamente, sin pasar por la
app. Y las reglas de Firestore permiten que cualquiera complete el `photoUrl`
de un producto que todavía no tiene foto, así que hay un camino de ida para
que un usuario arbitrario llene la cuenta con archivos.

Un preset sin restringir convierte eso en un vector de abuso real.

## Configuración del preset

En la consola de Cloudinary: **Settings → Upload → Upload presets**, o por API.

| Ajuste | Valor | Por qué |
|---|---|---|
| Signing mode | `Unsigned` | Es lo que permite la subida desde la app sin llevar la API secret en el dispositivo. |
| Allowed formats | `jpg,jpeg,png,webp` | Rechaza cualquier cosa que no sea una imagen. ** Tiene que incluir `webp`: es el formato que produce `ImageCompressor`, y si falta, las subidas de la app empiezan a fallar.** |
| Disallow public ID | `true` | Impide que el usuario elija el `public_id` del asset y evita colisiones o sobrescrituras. |
| Folder / Asset folder | `products` | Confina las subidas a una sola carpeta. Nadie puede escribir en cualquier lado. |
| Overwrite | `false` | Nadie pisa assets existentes. Cloudinary ya lo fuerza en subidas unsigned. |
| Unique filename | `true` | Evita colisiones de nombre entre subidas. |
| Tags | `app:compara-precios` | Permite distinguir y auditar lo que sube la app. |

Opcional pero recomendable, si la cuenta tiene los add-ons:

- **Incoming transformation** que limite las dimensiones (por ejemplo
  `c_limit,w_1200,h_1200,q_auto`): así no se guarda una foto de 12 megapíxeles
  servida tal cual.
- **Moderation** (`moderation: manual`): las imágenes quedan pendientes hasta
  que alguien las aprueba.

### Con la API de administración

```bash
curl -X POST https://api.cloudinary.com/v1_1/<CLOUD_NAME>/upload_presets \
  -u "<API_KEY>:<API_SECRET>" \
  -d "name=app_productos_unsigned" \
  -d "unsigned=true" \
  -d "allowed_formats=jpg,jpeg,png,webp" \
  -d "disallow_public_id=true" \
  -d "folder=products" \
  -d "overwrite=false" \
  -d "unique_filename=true" \
  -d "tags=app:compara-precios"
```

## El tamaño de archivo no se puede limitar en el preset

Cloudinary no soporta un límite de tamaño por preset: el límite se aplica en
la cuenta (Usage Limits) o en el cliente. Por eso la app valida antes de
subir, en `CloudinaryUploader`:

- **Formato**: solo `jpg`, `jpeg`, `png` y `webp`. Cualquier otra extensión se
  rechaza antes de tocar la red.
- **Tamaño**: máximo 10 MB por archivo.

Las fotos que sube la app vienen comprimidas (`ImageCompressor` las deja en 400
px de lado máximo y en webp), así que quedan muy por debajo del límite.

## La carpeta: preset vs. app

La app manda `folder = products/<código de barras>` en cada subida. `folder` sí
es un parámetro permitido en una subida unsigned, pero **si el preset define
una carpeta, gana el preset** y la carpeta de la app se ignora.

Las dos opciones, con su trade-off:

| | Carpeta fija en el preset (recomendado) | Carpeta solo en la app |
|---|---|---|
| Dónde queda cada foto | Todas en `products/` | En `products/<código de barras>` |
| ¿Alguien puede escribir fuera? | No | Sí: quien llame a la API a mano elige la carpeta |

La opción segura es la carpeta fija en el preset: el precio es perder la
organización por código de barras.

Si en algún momento se quiere la organización por producto **y** seguir
contenido, la alternativa es el modo de carpetas dinámicas de Cloudinary
(`asset_folder` como base y `folder` como subcarpeta dentro de la base). Eso ya
no es un ajuste de la consola y conviene revisarlo con la documentación de
Cloudinary antes de cambiarlo.

## Verificación

Después de tocar el preset, conviene comprobar:

1. Subir un `.pdf` con el preset → tiene que ser rechazado por formato.
2. Subir un `.webp` → tiene que entrar y quedar en la carpeta del preset.
3. Intentar elegir un `public_id` → tiene que ser ignorado.
4. Confirmar que en la consola no aparecen assets fuera de la carpeta.

## La solución de fondo

Con un preset *unsigned*, el nombre del preset es público por definición:
está en el APK de cualquiera. Presets bien restringidos acotan el daño, pero el
nombre sigue siendo descubrible.

Para cerrarlo del todo, la subida tiene que pasar por un backend propio (por
ejemplo una Cloud Function) que firme la subida con la API secret y valide
todo del lado del servidor. Es un cambio de arquitectura: la app pasaría a
pedir la subida al backend en vez de hablar directo con Cloudinary.
