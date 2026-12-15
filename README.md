# Banco Cordillera — transferencias interbancarias

Implementacion funcional en **Java 17, Spring Boot WebFlux, Reactor, R2DBC y
H2 persistente**. Sin interfaz grafica, JPA ni llamadas `block()`.

**Etapa actual:** funcionalidad primero. Las pruebas unitarias y de contrato
estan pendientes por solicitud del candidato; esta NO es todavia la entrega
completa del enunciado.

## Ejecutar localmente en Windows

Requisitos: JDK 17+ con `java` y `keytool` en PATH, PowerShell y acceso a Maven
Central la primera vez. No requiere Maven instalado ni Docker.

Desde la raiz:
```powershell
.\mvnw.cmd -DskipTests package
.\scripts\Initialize-Local.ps1
```

El segundo comando se ejecuta **una sola vez**: genera secretos aleatorios,
certificados TLS y confianza mutua en `.local`, ignorada por Git y con permisos
restringidos al usuario local. Nunca subir esa carpeta ni compartir su contenido.
Los certificados de desarrollo vencen en 30 dias. No son para produccion.
Si `.local\dev-secrets.json` ya existe (como despues de esta construccion),
omitir Initialize-Local y usar directamente Start-Local; no sobrescribir llaves.

En una terminal:
```powershell
.\scripts\Start-Local.ps1 -Service simulator
```

En otra:
```powershell
.\scripts\Start-Local.ps1 -Service bank
```

API: `http://127.0.0.1:8080`. RCI: `https://localhost:8443`, **mTLS obligatorio**
y `X-Api-Key`. Un navegador o curl sin certificado de cliente no accede a RCI.
Los scripts cargan variables de entorno, no hacen bypass de TLS.
Detener con Ctrl+C. El servicio y simulador usan archivos distintos y conservan
estado al reiniciar; las semillas no restauran saldos ni borran transferencias.
No ejecutar dos instancias sobre el mismo archivo H2.

Si PowerShell bloquea scripts, revisar la politica corporativa antes de
cambiarla; no se requiere desactivar seguridad de forma global.

## API y ejemplos

El header de identidad solo es confiable si lo fija el gateway. La API local
queda ligada a loopback: **no exponerla directamente a Internet**.
Errores siempre `{"codigo","mensaje"}`; cuentas de respuesta enmascaradas.

### Registrar transferencia

```powershell
$headers = @{
  'X-Cliente-Documento' = 'CC 1037654321'
  'Idempotency-Key' = [Guid]::NewGuid().ToString()
}
$body = @{
  cuenta_origen = '10020003344'
  banco_destino = '0051'
  cuenta_destino = '4410098877'
  documento_destino = 'CC 52998123'
  valor = 250000
  descripcion = 'Arriendo noviembre'
} | ConvertTo-Json
$transfer = Invoke-RestMethod -Method Post -Uri 'http://127.0.0.1:8080/v1/transferencias' `
  -Headers $headers -ContentType 'application/json' -Body $body
$transfer
```

202, despues del commit local:
```json
{
  "id": "uuid",
  "estado": "EN_PROCESO",
  "valor": 250000,
  "gmf": 1000,
  "cuenta_origen": "****3344",
  "cuenta_destino": "****8877",
  "creada_en": "2026-12-15T00:00:00Z"
}
```

Repetir con **los mismos `$headers` y `$body`** devuelve el mismo id y su estado
actual, sin otro debito. Cambiar el cuerpo con esa clave devuelve 409
`IDEMPOTENCIA_CONFLICTO`. Una nueva intencion de pago requiere nueva clave.

### Consultar transferencia
```powershell
Invoke-RestMethod -Uri "http://127.0.0.1:8080/v1/transferencias/$($transfer.id)" -Headers $headers
```

200, estados EN_PROCESO/COMPLETADA/RECHAZADA. Rechazo incluye
`motivo_rechazo: RECHAZADA_POR_RCI`; valor y GMF se revierten atomicamente.
Consulta ajena o inexistente: 404 sin revelar existencia.

### Consultar movimientos
```powershell
$identity = @{ 'X-Cliente-Documento' = 'NIT 900123456-7' }
$page = Invoke-RestMethod -Headers $identity -Uri `
  'http://127.0.0.1:8080/v1/cuentas/20050000418/movimientos?desde=2026-11-01&hasta=2026-11-30&tamano=2'
$page
if ($page.siguiente_cursor) {
  $cursor = [Uri]::EscapeDataString($page.siguiente_cursor)
  Invoke-RestMethod -Headers $identity -Uri `
    "http://127.0.0.1:8080/v1/cuentas/20050000418/movimientos?cursor=$cursor"
}
```

- Fechas inclusivas ISO, dia bancario America/Bogota.
- Rango maximo 31 dias dentro de los ultimos 13 meses; por defecto ultimos 31 dias.
- Tamano 1–200, por defecto 50. Orden fecha DESC, id DESC.
- Respuesta: `movimientos` con id/fecha_hora/tipo/valor/referencia y
  `siguiente_cursor` solo cuando hay mas filas.
- Continuar usando **solo cursor**, sin combinarlo con otros filtros.
- Cursor firmado, ligado a identidad/cuenta y filtros, vence en 15 minutos.
  La frontera temporal inicial excluye nuevas escrituras durante el recorrido.
- No hay pagina numerica, OFFSET ni COUNT de historial completo.
- Para 13 meses, el ERP recorre ventanas de hasta 31 dias; no una peticion ilimitada.
- 120 peticiones/minuto por cliente y cuatro simultaneas; exceso: 429 con Retry-After.

Las fechas de ejemplo corresponden al historial de octubre/noviembre de 2026.
Si ya no estan dentro de los 13 meses en linea, usar fechas vigentes.

### Errores

| HTTP | Codigo |
|---|---|
| 400 | VALIDACION: headers, JSON, fechas o cursor invalidos |
| 403 | CUENTA_AJENA |
| 404 | NO_ENCONTRADA |
| 409 | IDEMPOTENCIA_CONFLICTO |
| 422 | CUENTA_NO_ACTIVA, FONDOS_INSUFICIENTES, LIMITE_DIARIO |
| 429 | DEMASIADAS_SOLICITUDES |
| 503 | NO_DISPONIBLE: recursos SQL no disponibles; reintentar con misma clave |
| 500 | ERROR_INTERNO con identificador de incidente, sin datos internos |

GMF: 0,4%, redondeado al peso; origen exento no genera movimiento GMF.
El disponible incluye retenciones y GMF; limite por documento suma todas las
cuentas y operaciones EN_PROCESO/COMPLETADA del dia. Rechazos liberan cupo.
Datos iniciales: ocho cuentas y doce movimientos exactos del enunciado;
saldos importados se consideran ya conciliados con ese extracto.

## Simular fallos externos

Cambiar solamente `banco_destino` en una nueva transferencia:

| Banco | Comportamiento del simulador |
|---|---|
| 0051 u otro normal | ACEPTADA, respuesta tras aproximadamente 900 ms |
| 9001 | RECHAZADA, con reversion local |
| 9002 | Respuesta lenta de 8 s |
| 9003 | POST devuelve 503; queda EN_PROCESO con backoff |
| 9004 | Guarda ACEPTADA y tarda 15 s: timeout del cliente; GET posterior reconcilia |
| 9005 | Tarda 15 s sin guardar orden: timeout antes de recepcion |
| 9007 | Guarda orden y devuelve 409; GET posterior confirma ACEPTADA |

Todo POST repetido con referencia ya almacenada devuelve 409 y no procesa
de nuevo. GET devuelve 404 si nunca recibio la referencia. Domingo 00:00–02:00
Bogota: mantenimiento; el worker pausa envios.

El worker consulta RCI antes de enviar; referencia inmutable de 16 caracteres,
lease recuperable, cuatro llamadas en paralelo y backoff con jitter. Nunca
mantiene una conexion SQL esperando una respuesta externa. No se devuelve
dinero por timeout/503: resultado incierto no equivale a rechazo.
Tras siete dias queda pendiente de conciliacion manual, sin nuevos envios
automaticos; no se sobrepasan los 90 dias de unicidad externa.

## Arquitectura y recorrido del codigo

```text
HTTP -> casos de uso -> dominio + puertos
                         ^
             adaptadores R2DBC / RCI
Worker -> caso de uso de despacho -> RCI -> finalizacion transaccional
```

- `domain`: Account, Transfer, TransferOrder, Movement y errores de negocio.
- `application`: TransferService, MovementService y DispatchTransfers.
- `application.port`: ledger, unidad transaccional, RCI, fingerprint y cursores.
- `infrastructure`: HTTP/seguridad, persistencia SQL, TLS/RCI, simulator y composicion.
- Solo las tres entidades bancarias: accounts, transfers, movements.
  El simulador tiene su propia tabla externa de ordenes; no es una entidad bancaria.
- Los casos de uso no conocen Spring; el dominio no conoce Reactor, SQL ni HTTP.
- Politicas monetarias en Account; transporte y serializacion en adaptadores.

## Verificacion de esta etapa

Compilacion:
```powershell
.\mvnw.cmd -DskipTests package
```

Medicion ligera, con API en ejecucion:
```powershell
.\scripts\Measure-Movements.ps1 -Requests 80
```

Resultados locales del 14 de diciembre de 2026:

| Verificacion | Resultado |
|---|---|
| Maven package, sin suites aplazadas | Exit code 0 |
| Flujos funcionales HTTP/RCI con mTLS | 38 comprobaciones correctas, exit code 0 |
| Libro persistido y reinicios | Saldos, movimientos e idempotencia verificados; limite diario entre dos cuentas concurrentes |
| POST, 60 intenciones nuevas, concurrencia 1, RCI indisponible | p95 13,98 ms; max 19,60 ms; exit code 0 |
| Semilla, 80 solicitudes secuenciales | p95 25,40 ms; max 27,39 ms |
| 2.000.000 de movimientos / 13 meses; 80 paginas consecutivas | p95 45,92 ms; max 66,53 ms; exit code 0 |
| Plan profundo sobre 2 M, pagina de 200 + lookahead | scanCount 201; index sorted |

Este comando falla si el p95 supera 300 ms o recibe errores. Usa la cuenta
de recaudo del ejemplo, cinco solicitudes de calentamiento y 80 medidas
secuenciales. **La semilla pequena no demuestra el umbral con 2 M de filas**.
Por eso tambien se midio una base aislada con 13 meses y dos millones de filas.
No se declara validado el trafico mixto ERP/APP ni una tabla global de 214 M.
La cuota por cliente puede producir 429 si se mide inmediatamente despues
de muchas consultas: esperar una nueva ventana de minuto, no desactivar limites.

### Repetir medicion con dos millones de movimientos

Generar una sola vez una base **separada** llamada performance-bank; no altera
la base banco. Se limita el proceso a 512 MB de heap y confirma lotes de 10.000.
Requiere al menos 1,5 GB libres de disco y aproximadamente un minuto.
No regenerar mientras esa base esta abierta por la API.

```powershell
.\scripts\Seed-Performance.ps1 -Rows 2000000
```

Detener la API habitual para liberar el puerto 8080. En una terminal:
```powershell
. .\scripts\Use-LocalEnvironment.ps1
java -Xmx512m -jar .\target\transferencias-0.1.0-SNAPSHOT.jar `
  '--spring.r2dbc.url=r2dbc:h2:file:///./.local/performance-bank;DB_CLOSE_ON_EXIT=FALSE;LOCK_TIMEOUT=1500'
```

En otra:
```powershell
.\scripts\Measure-Movements.ps1 -Requests 80 -From '2026-11-01' -To '2026-11-30' `
  -Dataset sinteticos-13-meses -Traverse
```

La medicion anterior recorre 16.000 movimientos, no repite solo pagina uno.
La historia sintetica se genera relativa al momento de ejecucion; si se
ejecuta mas adelante, escoger un rango de 30/31 dias dentro de esa historia.
No confundir estos datos ficticios con saldos conciliados del banco.

La primera medicion representativa dio p95 766,10 ms y fallo: H2 ordenaba toda
la ventana (151.903 filas leidas). Se corrigio a busqueda por frontera del cursor,
sin dos cotas superiores redundantes, y ORDER BY incluye el prefijo constante
cuenta del indice. El plan final lee 201 filas, sin cambiar el orden observable.

Pruebas automatizadas futuras, comando previsto:
```powershell
.\mvnw.cmd test
```

**Todavia no hay suites unitarias/de contrato**: ejecutar `test` ahora no
constituye evidencia de pruebas. Proxima etapa: reglas de Account y casos
de uso con Clock fijo; contrato mTLS/JSON/409/503/timeouts; integracion y
concurrencia transaccional; reinicios y carga representativa.
Las verificaciones de esta etapa tambien cubrieron timeout antes de recepcion,
503 sin reversion, limite de 120 solicitudes/min (la numero 121 devuelve 429),
UUID canonico y coerciones JSON rechazadas. Fueron comprobaciones locales,
no suites JUnit versionadas. Los procesos de verificacion se detuvieron y las
bases sinteticas se eliminaron; banco y RCI iniciaran con sus semillas limpias.

## Documentacion

- [DECISIONES.md](DECISIONES.md): supuestos, alternativas, trade-offs y pendientes.
- [INCIDENTE.md](INCIDENTE.md): cronologia, causa raiz y prevencion.
- [RIESGOS.md](RIESGOS.md): probabilidad, impacto y mitigaciones.
- [GUIA-EXTENSION.md](GUIA-EXTENSION.md): agregar consulta de saldo sin acoplar capas.

No se hace push ni se versionan datos locales. Antes de operar en produccion:
PostgreSQL y planes reales, gateway confiable, secretos y volumen cifrados,
alertas de backlog/leases, conciliacion manual y pruebas completas.
