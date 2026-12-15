# Mejoras futuras

La implementación actual resuelve el alcance de la prueba y se ejecuta
localmente. En este documento dejo las mejoras que consideraría para llevarla
a un entorno productivo y acompañar su crecimiento. Son propuestas: no
significa que ya estén implementadas ni que formen parte del alcance entregado.

Mi prioridad sería fortalecer la operación y medir con una carga representativa
antes de agregar componentes. No introduciría Redis, un broker o microservicios
solo por hacer la arquitectura más grande.

## 1. Migrar de H2 a PostgreSQL

Actualmente ya uso una base de datos relacional: H2. La mejora sería pasar a
PostgreSQL como motor productivo, no agregar persistencia relacional desde cero.
H2 facilita ejecutar la prueba, pero no demuestra por sí solo el comportamiento
de un banco con varias instancias y grandes volúmenes.

Para realizar esa migración:

- Incorporaría el driver R2DBC de PostgreSQL, manteniendo el acceso reactivo.
- Versionaría los cambios de esquema con una herramienta como Flyway o
  Liquibase. Ejecutaría las migraciones como una etapa controlada del despliegue,
  sin introducir llamadas JDBC bloqueantes en las peticiones WebFlux.
- Revisaría tipos, secuencias, restricciones y diferencias del dialecto SQL.
  Conservaría la unicidad de la idempotencia, las referencias y los movimientos.
- Verificaría bloqueos por cliente, aislamiento transaccional, concurrencia
  entre cuentas, rollback y reversión con PostgreSQL real.
- Volvería a medir la consulta por cursor con `EXPLAIN (ANALYZE, BUFFERS)`.
  No asumiría que el plan observado en H2 se conserva en otro motor.
- Definiría respaldos, recuperación a un punto en el tiempo y simulacros de
  restauración. Preservaría referencias y secuencias para no reutilizarlas al
  recuperar el servicio.

**Cuándo la daría por lista:** cuando las pruebas del libro y los flujos reales
pasen sobre PostgreSQL, se cumplan los presupuestos medidos y una restauración
de prueba conserve saldos, movimientos e idempotencia.

## 2. Incorporar caché donde aporte valor

Evaluaría una caché distribuida como Redis si las métricas muestran consultas
repetidas y una tasa de aciertos que justifique su costo. Una caché local podría
servir para datos no sensibles y poco cambiantes en una sola instancia, pero
agregaría inconsistencias si cada réplica conserva una versión diferente.

No usaría la caché como solución al incidente de paginación profunda. Los ERP
recorren páginas distintas y pueden obtener muy pocos aciertos, como ocurrió
con la caché del servicio heredado. El cursor, el índice y los límites de
consulta seguirían siendo necesarios.

### Qué consideraría almacenar

- Catálogos de bancos o parámetros de consulta poco variables, si se incorporan
  al producto y tienen una política clara de actualización.
- Ventanas de historial ya cerradas, únicamente si las mediciones muestran
  reutilización y se define cómo tratar reversiones o cargas retroactivas.

### Qué no delegaría a la caché

- La autorización del cliente sobre una cuenta.
- El saldo disponible para decidir un débito.
- El consumo del límite diario.
- La unicidad de una Idempotency-Key o de una referencia RCI.
- La confirmación de una transferencia cuyo resultado todavía es incierto.

Esas garantías seguirían respaldadas por la base de datos y sus transacciones.
Inicialmente tampoco cachearía saldos ni transferencias EN_PROCESO: una lectura
desactualizada puede confundir al cliente, aunque no participe en el débito.

Para las consultas elegidas definiría TTL, tamaño máximo, invalidación después
del commit y protección contra múltiples recargas simultáneas. Las claves
incluirían el alcance autorizado, los filtros y la frontera del cursor, sin
cuentas ni documentos en claro. Redis tendría controles de acceso, cifrado y
una política de retención acorde con los datos almacenados.

**Cuándo la daría por lista:** cuando reduzca latencia y consultas a la base
con datos medidos, no filtre información entre clientes y su caída permita
consultar la fuente original con carga acotada. Esa degradación sería explícita
y observable; nunca devolvería datos inventados ni un saldo cero por un error.

## 3. Observabilidad y conciliación operativa

Agregaría métricas con Micrometer y un backend de monitoreo, más trazas
distribuidas con OpenTelemetry. Mediría:

- p95/p99 por endpoint, errores y solicitudes rechazadas por cuota.
- Ocupación y espera de conexiones SQL/RCI.
- Cantidad y antigüedad de transferencias pendientes.
- Reintentos, timeouts, respuestas 409/503 y tiempo hasta el estado terminal.
- Filas leídas por página de movimientos y tasa de aciertos de una futura caché.

Las métricas no usarían documentos o cuentas como etiquetas. Las trazas
mantendrían correlación técnica sin registrar cuerpos, credenciales ni datos
sensibles.

También definiría un procedimiento de conciliación con responsable, alertas y
auditoría. Hoy las operaciones de más de siete días quedan pendientes de
resolución manual; antes de producción esa tarea necesita una operación real.
Una herramienta interna futura requeriría permisos y trazabilidad propios,
separados de los tres endpoints públicos de esta entrega.

**Criterio de aceptación:** detectar una operación estancada antes del límite
automático y poder investigarla sin reenviar con otra referencia ni devolver
dinero por asumir que un timeout equivale a rechazo.

## 4. Fortalecer seguridad y ejecución con varias instancias

Para producción movería las credenciales a un gestor de secretos e incorporaría
rotación de certificados/API keys, alertas de vencimiento y pruebas de revocación.
El material generado en el entorno local no sustituye esa gestión.

El gateway sería la única entrada al servicio, con un canal autenticado hacia
el banco. Eliminaría cualquier encabezado de identidad enviado por el usuario
antes de establecer `X-Cliente-Documento`.

### Autenticación con OAuth 2.0 / OpenID Connect y JWT

Como evolución de seguridad integraría un proveedor de identidad mediante
OAuth 2.0 / OpenID Connect, usando access tokens JWT firmados cuando ese sea
el formato emitido para la API. No construiría un emisor de tokens ni una
gestión de contraseñas propios dentro del servicio de transferencias.

El enunciado actual delega la autenticación al gateway y el servicio confía
en el encabezado que este establece. Mantendría ese contrato en la entrega:
JWT sería una evolución del perímetro, no un requisito pendiente del alcance
actual ni un motivo para agregar ahora endpoints de login.

Para incorporarlo:

- Validaría firma, emisor, audiencia, expiración y fecha de validez, con
  algoritmos permitidos explícitamente y rotación de claves mediante JWKS.
  Decodificar el token no equivale a validar su autenticidad.
- El gateway establecería la identidad a partir de un token válido y de su
  relación con el cliente bancario; nunca de un documento enviado libremente
  por el consumidor.
- Definiría permisos de lectura y registro de transferencias. Tener un token
  válido o un permiso general no autorizaría consultar cuentas ajenas:
  conservaría la validación de titularidad en los casos de uso.
- Si el diseño exige validar también el token en el servicio, usaría Spring
  Security OAuth2 Resource Server compatible con WebFlux. Acordaría antes el
  cambio de contrato y no confiaría simultáneamente en dos identidades que
  puedan contradecirse.
- Usaría tokens de acceso cortos y dejaría renovación, cierre de sesión y
  políticas de revocación en el proveedor de identidad. Definiría cómo
  responder ante una credencial comprometida; un JWT no queda revocado
  automáticamente por cerrar una sesión.
- No incluiría saldos, cuentas ni datos innecesarios en los claims. Un JWT
  firmado no implica contenido cifrado; nunca registraría tokens completos,
  encabezados Authorization ni secretos.

**Cómo lo probaría:** token ausente, vencido, con firma alterada, emisor o
audiencia incorrectos, permisos insuficientes, rotación de claves y acceso a
cuentas de otro cliente. Distinguiría 401 por autenticación inválida de 403
por falta de permisos; conservaría la política de no revelar existencia de
transferencias ajenas. El token válido también debe permitir completar el
flujo autorizado sin cambiar sus garantías de idempotencia.

Al escalar, coordinaría las cuotas por cliente en el gateway o en un mecanismo
distribuido. Los límites actuales en memoria seguirían sirviendo como protección
local, pero no representarían una cuota global entre réplicas.

**Criterio de aceptación:** rotar secretos sin perder control del servicio,
rechazar identidades no confiables y mantener los límites acordados aunque
varias instancias atiendan al mismo cliente.

## 5. Ampliar resiliencia sin debilitar la consistencia

Evaluaría un circuit breaker para dejar de presionar a RCI durante fallas
sostenidas. Complementaría los timeouts, el backoff y los límites de concurrencia
existentes; no los reemplazaría.

Mantendría la fila de transferencia como trabajo durable mientras sea suficiente.
Si el volumen exige separar el despacho, consideraría un broker con outbox
transaccional y consumidores idempotentes. No publicaría un mensaje y guardaría
el débito como dos operaciones independientes: eso abre una ventana de pérdida
o duplicación de trabajo.

Ni un broker ni un circuit breaker garantizan por sí solos un pago único.
Conservaría la referencia RCI inmutable, la consulta de reconciliación y la
finalización atómica del libro.

**Criterio de aceptación:** ante desconexiones, reinicios y entregas repetidas,
no aparece un débito, pago o reversión adicional y el pendiente sigue siendo
recuperable.

## 6. Automatizar entrega y pruebas sobre infraestructura real

Como siguiente paso de ingeniería incorporaría:

- Un pipeline de CI que ejecute `.\mvnw.cmd verify`, revise dependencias y
  construya un artefacto identificable por commit.
- Pruebas con PostgreSQL mediante Testcontainers, incluyendo concurrencia,
  planes de consulta y recuperación de leases.
- Una ejecución automatizada de los flujos del JAR con certificados efímeros,
  sin depender del material de desarrollo de una máquina particular.
- Pruebas adicionales de vencimiento de certificados y caídas en las ventanas
  entre recepción externa y confirmación local.
- Una imagen de contenedor con usuario no privilegiado, configuración externa,
  comprobaciones de disponibilidad y apagado ordenado.

La imagen facilitaría reproducir el despliegue; no implicaría adoptar Kubernetes
sin una necesidad operativa concreta.

## 7. Validar escala y facilitar conciliaciones masivas

Repetiría las mediciones con varias descargas ERP al mismo tiempo que registros
de transferencias y consultas APP. La medición local actual de dos millones de
movimientos es útil, pero no demuestra el rendimiento de todas las cuentas bajo
carga mixta ni de una tabla global de 214 millones de filas.

Solo después de revisar los planes y las métricas evaluaría particionamiento
temporal, archivado y réplicas de lectura. Una réplica puede tener retraso:
no la usaría para autorizar débitos ni para prometer lectura inmediata del
estado recién escrito.

Si las descargas completas se vuelven frecuentes, propondría una exportación
asíncrona con acceso protegido y vencimiento, en lugar de ocupar indefinidamente
la API transaccional. Sería una ampliación de producto, no un endpoint ya incluido.

**Criterio de aceptación:** mantener POST p95 ≤ 800 ms y movimientos p95 ≤ 300 ms
en un perfil de carga documentado, sin duplicados, pérdida de movimientos ni
agotamiento de recursos por un solo consumidor.

## 8. Formalizar pruebas de aceptación con negocio

Además de las pruebas técnicas existentes, acordaría escenarios de aceptación
con negocio y QA. Su objetivo sería demostrar que el servicio resuelve la
operación bancaria esperada, no solamente que responde un HTTP 200 o 202.

Los describiría en formato Dado/Cuando/Entonces, vinculados a cada regla del
enunciado. Podrían automatizarse con JUnit y clientes HTTP; evaluaría Cucumber
solo si el equipo necesita mantener esos escenarios en Gherkin. La herramienta
no sustituye acordar los resultados esperados.

| Escenario | Resultado observable esperado |
|---|---|
| Transferencia válida con GMF | Registro EN_PROCESO, un débito del valor y otro del GMF con igual referencia; COMPLETADA tras aceptación RCI. |
| Cuenta exenta o con retenciones | No se cobra GMF a la exenta; el dinero retenido no se puede transferir. |
| Reintento por pérdida de respuesta | La misma clave y cuerpo recuperan la misma transferencia, sin débito adicional. |
| Misma clave con otro destinatario o valor | Conflicto explícito y libro sin cambios adicionales. |
| App y web transfieren desde cuentas del mismo cliente | Respetan juntas el saldo disponible y el límite diario del documento. |
| RCI rechaza | Estado RECHAZADA y devolución exacta del valor y GMF, una sola vez. |
| RCI demora o falla después de recibir | No se presupone rechazo; se consulta la referencia y se conserva la consistencia. |
| ERP recorre movimientos y hay nuevas escrituras | Orden estable, sin repetir filas, y respeto de la frontera temporal de la descarga. |
| Cliente intenta leer información ajena | No obtiene datos, aunque su identidad esté autenticada correctamente. |
| Reinicio entre registro y finalización | El trabajo pendiente se recupera sin perder ni duplicar dinero. |

Ejemplo de un escenario que negocio podría revisar:

> **Dado** un cliente con 1.000.000 disponibles en una cuenta no exenta,
>
> **cuando** transfiere 250.000 y la RCI rechaza la orden,
>
> **entonces** se registran el débito de 250.000 y el GMF de 1.000, sus dos
> reversiones con la misma referencia y el estado RECHAZADA; el saldo final
> vuelve a 1.000.000. Repetir la solicitud no genera otros movimientos.

Estas pruebas usarían identidades y datos sintéticos aislados, el servicio
desplegado y la RCI simulada con fallos controlados. Comprobarían tanto la
respuesta como los efectos persistidos, con esperas acotadas para la
finalización asíncrona, sin sleeps arbitrarios.

**Cuándo las daría por listas:** cuando los escenarios acordados tengan
trazabilidad con requisitos, resultados reproducibles y ninguna diferencia
monetaria pendiente de explicar. Esta sería una ampliación de la evidencia
actual: ya existen pruebas de reglas, contrato e integración y seis flujos
automatizados contra el JAR.

## 9. Ampliar las pruebas de performance

Mantendría la medición ligera disponible y agregaría una batería repetible con
una herramienta como k6 o Gatling. La ejecutaría contra PostgreSQL y el artefacto
desplegado, con un generador de carga separado y recursos documentados, para
no confundir un límite del cliente de pruebas con uno del servicio.

### Perfiles que mediría

- **Carga habitual:** mezcla de registros y consultas APP/WEB con descargas ERP,
  usando cuentas pequeñas y cuentas de entre 600.000 y dos millones de movimientos.
- **Carga creciente:** incremento gradual de usuarios o tasa de llegada hasta
  identificar el punto de saturación, sin fijar una capacidad comercial antes
  de medirla.
- **Picos:** aumentos bruscos y recuperación posterior; verificaría las cuotas
  y que un ERP no impida operar a otros clientes.
- **Duración prolongada:** carga sostenida para detectar crecimiento de memoria,
  conexiones no liberadas y acumulación de transferencias pendientes.
- **Dependencia degradada:** RCI con respuestas de 900 ms, 8 segundos, 503 y
  timeouts antes/después de recepción. Observaría el despacho y su recuperación.
- **Caché fría, caliente y caída:** si se incorpora caché, compararía los tres
  escenarios y la tasa real de aciertos con la línea base sin caché.

Usaría claves nuevas para medir el costo de registrar transferencias y una
proporción explícita de reintentos para medir idempotencia. Repetir siempre
la misma clave o consultar solo la primera página daría resultados engañosos.
Los clientes sintéticos tendrían saldos y cupos suficientes para el escenario;
los rechazos de negocio intencionales se medirían por separado.

### Métricas y criterios de salida

- POST p95 ≤ 800 ms y movimientos p95 ≤ 300 ms para la mezcla y el volumen
  acordados. Separaría resultados por endpoint y tipo de cuenta para que un
  promedio global no oculte las cuentas masivas.
- p99, throughput, errores inesperados, latencia de adquisición de conexiones,
  CPU, memoria, pausas GC y trabajo SQL por página.
- Respuestas 429 esperadas al exceder cuota, distinguiéndolas de errores
  inesperados y mostrando también qué proporción de solicitudes fue rechazada.
  No declararía éxito ocultando solicitudes lentas o fallidas.
- Tiempo desde el 202 hasta el estado terminal y antigüedad del backlog.
  Responder rápido el POST no demuestra que la transferencia termine rápido;
  acordaría un objetivo separado para esa finalización según el escenario RCI.
- Ausencia de doble débito, doble reversión y diferencias de conciliación antes
  y después de la carga. Rendimiento no justifica relajar esas invariantes.

Cada informe incluiría commit, entorno, volumen, mezcla, calentamiento,
duración, concurrencia/tasa de llegada y resultados de todas las solicitudes.
Ejecutaría una comprobación corta en CI y reservaría estrés y duración prolongada
para un entorno aislado, nunca contra clientes o dinero reales.

**Cuándo las daría por listas:** cuando el perfil acordado cumpla los umbrales,
el sistema recupere su comportamiento tras los picos/fallos y el libro cierre
sin diferencias. Si no cumple, conservaría el resultado fallido como evidencia
y corregiría el cuello de botella antes de afirmar mayor capacidad.

## Orden en que abordaría las mejoras

| Prioridad | Mejora | Motivo |
|---|---|---|
| Alta | PostgreSQL, migraciones y restauración probada | Validar el libro en el motor productivo y proteger su recuperación. |
| Alta | Observabilidad, conciliación y secretos | Poder operar pendientes e incidentes con seguridad. |
| Alta | Aceptación con negocio y trazabilidad | Validar resultados bancarios completos, no solo respuestas HTTP. |
| Alta | CI y pruebas de performance/concurrencia real | Detectar regresiones y conocer la capacidad antes de desplegar. |
| Alta antes de exposición productiva | OAuth 2.0 / OIDC y JWT en el perímetro | Integrar identidad y permisos sin sustituir la titularidad ni el contrato actual del gateway. |
| Media | Cuotas distribuidas y circuit breaker | Acompañar el escalado y las fallas prolongadas de RCI. |
| Condicionada a mediciones | Caché | Reducir lecturas repetidas sin ocultar consultas costosas ni datos obsoletos. |
| Condicionada al volumen | Broker, particionamiento y exportaciones | Resolver necesidades demostradas, no agregar infraestructura por anticipación. |

Estas propuestas complementan los límites y riesgos descritos en
[RIESGOS.md](RIESGOS.md) y las decisiones de [DECISIONES.md](DECISIONES.md).
Mantendría los mismos principios: dependencias hacia los casos de uso,
responsabilidades claras y consistencia del dinero por encima de una mejora
aparente de velocidad.
