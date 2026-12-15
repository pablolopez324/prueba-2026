# Registro de decisiones — DS-BE-20261119-s6ze

Inicio: 2026-12-14 19:21 -05:00 · Fin de la Parte 1 con pruebas: 2026-12-14 20:37:21 -05:00 · Fin de validación técnica: 2026-12-14 20:55:09 -05:00.

Trabajé primero en la funcionalidad y después en las pruebas. El primer cierre
funcional de la Parte 1 fue a las 19:47 y el cierre de la etapa inicial a las
20:06; conservo esas horas para no confundir una API funcionando con una entrega
verificada. La suite completa ya ejecutó 224 casos sin fallos, errores ni
omisiones. Estas son horas registradas del trabajo local, no una certificación
de una evaluación cronometrada de 120 minutos.

## Supuestos

| # | Supuesto | Por que lo asumi | Que cambiaria si es falso |
|---|---|---|---|
| 1 | Los saldos iniciales ya incorporan el historial migrado. | El extracto no es el libro contable completo. | Reconciliar saldos antes de importar. |
| 2 | El dia bancario usa America/Bogota; GMF no consume limite diario. | El limite habla de valor transferido. | Ajustar politica de limite y zona. |
| 3 | Una operacion rechazada libera cupo diario. | No se envio dinero y se revierte el debito. | Contabilizar tambien rechazos. |
| 4 | El servicio solo se expone a traves de un gateway confiable. | El encabezado de identidad no tiene firma propia. | Agregar autenticacion entre gateway y servicio. |

## Decisiones

### D-01 Java 17 y Spring Boot WebFlux
- **Tema:** stack
- **Contexto:** El stack requerido es Java con WebFlux; tengo Java 17 disponible para ejecutar todo localmente.
- **Alternativas consideradas:** MVC/JDBC es sencillo pero bloqueante; WebFlux/R2DBC mantiene el flujo reactivo.
- **Decision:** Elegí WebFlux, Reactor, WebClient y R2DBC, con Maven Wrapper.
- **Por que:** Evitar bloquear event loops, especialmente ante RCI lenta.
- **Consecuencias y trade-offs:** Mayor cuidado con transacciones reactivas; sin JPA ni llamadas block().
- **Donde se ve:** pom.xml, BankApplication.java.

### D-02 Monolito modular con puertos y adaptadores
- **Tema:** arquitectura
- **Contexto:** Solo tres entidades y tres endpoints.
- **Alternativas consideradas:** Microservicios agregan operacion; capas acopladas al framework dificultan aislar reglas.
- **Decision:** Separé dominio Java, casos de uso y puertos de los adaptadores HTTP, SQL y RCI.
- **Por que:** Bajo acoplamiento sin crear modulos Maven o servicios innecesarios.
- **Consecuencias y trade-offs:** Se comparte proceso; separacion por paquetes e interfaces.
- **Donde se ve:** paquetes domain, application, infrastructure.

### D-03 Base relacional local persistente
- **Tema:** datos
- **Contexto:** Ejecucion local sin depender de un servidor instalado.
- **Alternativas consideradas:** PostgreSQL es preferible en produccion; H2 en memoria pierde el estado al reiniciar.
- **Decision:** Usé H2 en archivo con R2DBC, restricciones e índices SQL y semillas no destructivas.
- **Por que:** Permite ejecutar y demostrar persistencia con Java solamente.
- **Consecuencias y trade-offs:** Una instancia por archivo; no afirmar escalabilidad de produccion con H2. Migrar SQL y validar planes/bloqueos en PostgreSQL antes de operar el banco.
- **Donde se ve:** application.yml, schema.sql, data.sql.

### D-04 Funcionalidad primero y pruebas como condición de cierre
- **Tema:** proceso
- **Contexto:** Empecé concentrándome en lo funcional, sin sacar las pruebas del alcance obligatorio.
- **Alternativas consideradas:** Implementar toda la bateria ahora; entregar sin verificar.
- **Decision:** Primero compilé y recorrí flujos reales; después agregué unitarias, contrato e integración, y ejecuté la suite completa antes del cierre.
- **Por que:** Respetar la secuencia solicitada sin afirmar calidad no demostrada.
- **Consecuencias y trade-offs:** La primera etapa no era una entrega completa. Ahora tengo evidencia automatizada, pero no la confundo con cobertura absoluta ni con validación productiva.
- **Donde se ve:** README.md, src/test/java y reportes Surefire generados por Maven.

### D-05 Transaccion y bloqueo por cliente
- **Tema:** datos
- **Contexto:** App y web pueden transferir simultaneamente desde cuentas distintas.
- **Alternativas consideradas:** Bloquear solo origen protege saldo, no limite entre cuentas; un mutex Java no protege otros procesos.
- **Decision:** Bloqueé todas las cuentas del documento, ordenadas por número, y leí el cupo bajo ese bloqueo. Grabo transferencia, saldo y movimientos en una transacción reactiva.
- **Por que:** La unidad de concurrencia del limite es el cliente, no la cuenta.
- **Consecuencias y trade-offs:** Escrituras del mismo cliente se serializan; clientes distintos no comparten ese bloqueo. Reversion usa el mismo orden.
- **Donde se ve:** TransferService, TransferLedger.lockCustomerAccounts, R2dbcBankLedger y BankLedgerIntegrationTest.

### D-06 Dinero entero y GMF sin desbordamiento
- **Tema:** diseno
- **Contexto:** Pesos enteros, 4 por mil redondeado; saldo retenido no disponible.
- **Alternativas consideradas:** double introduce errores; BigDecimal en cada columna es innecesario para pesos enteros.
- **Decision:** Representé pesos con long, calculé GMF con cociente/resto y comparé diferencias para evitar sumas que desborden.
- **Por que:** Exactitud; 1.234.567 genera 4.938; una cuenta exenta genera cero.
- **Consecuencias y trade-offs:** API soporta enteros de 64 bits; no admite decimales ni coercion de floats.
- **Donde se ve:** Account, TransferOrder, configuracion Jackson.

### D-07 Idempotencia persistente por cliente
- **Tema:** patron
- **Contexto:** El canal reintenta con la misma clave; puede haber solicitudes simultaneas.
- **Alternativas consideradas:** Cache pierde claves al reiniciar; comparar solo monto no detecta cambios de destinatario.
- **Decision:** Persistí UNIQUE(documento, clave), UUID y SHA-256 del cuerpo canónico de seis campos. La repetición devuelve el mismo id/estado actual; otro cuerpo produce 409.
- **Por que:** No debitar dos veces; el bloqueo por cliente ordena solicitudes concurrentes.
- **Consecuencias y trade-offs:** No se expiran claves; requiere retencion y gestion de crecimiento. Claves no se consumen cuando la transaccion falla.
- **Donde se ve:** transfers, RequestFingerprint, TransferService.register.

### D-08 Fila de transferencia como cola durable
- **Tema:** patron
- **Contexto:** RCI p50 900 ms ya supera POST p95 800 ms.
- **Alternativas consideradas:** Enviar dentro del POST viola presupuesto; cola en memoria pierde trabajo; broker/outbox separado agrega infraestructura y otra entidad.
- **Decision:** Hice que POST responda 202 EN_PROCESO después del commit. Usé transfers como registro de trabajo pendiente recuperado por un worker periódico.
- **Por que:** Registro local rapido sin perder la intencion de envio.
- **Consecuencias y trade-offs:** Consistencia eventual; cliente consulta GET; cola y antiguedad deben monitorearse.
- **Donde se ve:** BankController, DispatchTransfers, TransferWorker.

### D-09 Referencia inmutable y reconciliacion
- **Tema:** integracion
- **Contexto:** Timeout no permite saber si se envio dinero; RCI no usa Idempotency-Key.
- **Alternativas consideradas:** Reintentar con nueva referencia duplica dinero; revertir por timeout puede devolver dinero ya enviado.
- **Decision:** Generé CRD + secuencia de 13 dígitos y persistí la referencia antes del I/O. Consulto primero; solo 404 permite POST con la misma referencia y 409 obliga a volver a consultar.
- **Por que:** Se usa la deduplicacion del contrato externo, no se promete un transporte exactly-once.
- **Consecuencias y trade-offs:** Puede retransmitirse la misma orden HTTP, nunca procesarse de nuevo bajo el contrato de unicidad. No restaurar secuencias hacia atras.
- **Donde se ve:** RciWebClient, rci_reference.

### D-10 Rechazo y reversion atomicos
- **Tema:** diseno
- **Contexto:** El valor y GMF deben regresar si RCI rechaza.
- **Alternativas consideradas:** Compensar sin transaccion puede dejar media reversion; reembolso por cualquier fallo confunde indisponibilidad con rechazo.
- **Decision:** Revierto solo un rechazo confirmado mediante REVERSO_TRANSFERENCIA y REVERSO_GMF positivos, con la misma referencia. Actualizo estado y saldo juntos.
- **Por que:** Una segunda finalizacion recarga estado y no repite movimientos.
- **Consecuencias y trade-offs:** Motivo publico normalizado RECHAZADA_POR_RCI para evitar filtrar texto externo sensible.
- **Donde se ve:** TransferService.settle, restricciones de movements.

### D-11 Timeouts, leases y backoff
- **Tema:** rendimiento
- **Contexto:** Picos externos de ocho segundos, 503 y procesos que pueden caer.
- **Alternativas consideradas:** Espera ilimitada agota recursos; reintento inmediato genera tormenta.
- **Decision:** Acoté conexión a 2 s, handshake a 3 s, lectura a 10 s y operación a 12 s; cuatro llamadas paralelas, lotes de ocho, lease de 45 s y backoff de 5–300 s más jitter de 1–4 s.
- **Por que:** GET+POST acotados quedan dentro del lease y fuera de transacciones SQL.
- **Consecuencias y trade-offs:** No hay circuit breaker distribuido; lease limita la recuperacion tras caida. Se evita mantenimiento domingo 00–02 Bogota.
- **Donde se ve:** RciConfiguration, DispatchTransfers, pending/claim/retryLater.

### D-12 Limite de reintentos automaticos
- **Tema:** riesgo
- **Contexto:** RCI garantiza referencia unica solo 90 dias.
- **Alternativas consideradas:** Reintentar indefinidamente puede duplicar tras vencer unicidad; rechazar por antiguedad puede devolver dinero ya enviado.
- **Decision:** Despacho automáticamente solo operaciones de hasta siete días; las más antiguas siguen EN_PROCESO para conciliación manual.
- **Por que:** Margen amplio frente a 90 dias sin inventar una respuesta externa.
- **Consecuencias y trade-offs:** Se requiere alerta y procedimiento operacional antes de produccion; el estado pendiente no es un rechazo.
- **Donde se ve:** DispatchTransfers.tick, RIESGOS.md.

### D-13 Paginacion por cursor y rangos
- **Tema:** rendimiento
- **Contexto:** Incidente por OFFSET sobre cuentas de hasta dos millones de movimientos.
- **Alternativas consideradas:** OFFSET es comodo pero relee prefijos; streaming ilimitado ocupa recursos sin aislamiento.
- **Decision:** Implementé keyset por fecha/id DESC, proyección de cinco columnas e índice cuenta/fecha/id. Acoté el rango a 31 días dentro de 13 meses y la página a 200, sin COUNT.
- **Por que:** El costo no debe crecer con numero de pagina.
- **Consecuencias y trade-offs:** Sin salto a pagina arbitraria; ERP recorre ventanas mensuales con cursor.
- **Donde se ve:** MovementService, R2dbcBankLedger.movements, INCIDENTE.md.

### D-14 Cursor firmado y ventana cerrada
- **Tema:** seguridad
- **Contexto:** Cursor del cliente no debe modificar alcance ni revelar cuenta/documento.
- **Alternativas consideradas:** Base64 de cuenta/fecha no es seguro; guardar cada cursor requiere estado adicional.
- **Decision:** Firmé el alcance, los filtros, el último par fecha/id y el vencimiento de 15 minutos con HMAC-SHA256. Fijé la frontera superior al iniciar el recorrido y comparo firmas en tiempo constante.
- **Por que:** Cursor autocontenido sin datos sensibles en claro; solo se usa para la cuenta/cliente autorizados.
- **Consecuencias y trade-offs:** Expiracion exige reiniciar ventana; no es snapshot MVCC de importaciones retroactivas. El secreto debe persistir entre reinicios.
- **Donde se ve:** SignedPageCursors, MovementService.

### D-15 Cuotas y aislamiento de recursos
- **Tema:** operacion
- **Contexto:** Un ERP no puede agotar todo el servicio.
- **Alternativas consideradas:** Aumentar pool agrava la saturacion; cache de paginas distintas tiene bajo acierto.
- **Decision:** Limité la admisión a 120 solicitudes/minuto, cuatro en vuelo por cliente y 128 globales; mapa acotado, pool SQL de 12 con espera máxima de 2 s y pool RCI separado.
- **Por que:** Admision antes de SQL y limites explicitos 429/503, sin colas ilimitadas.
- **Consecuencias y trade-offs:** Cuota en memoria por instancia; en produccion debe centralizarla el gateway. Presupuestos p95 requieren carga real, no solo limites configurados.
- **Donde se ve:** ClientAdmissionFilter, application.yml, RciConfiguration.

### D-16 TLS mutuo y secretos locales
- **Tema:** seguridad
- **Contexto:** RCI exige certificado de cliente y API key; no deben versionarse.
- **Alternativas consideradas:** HTTP o trust-all simplifican demo pero incumplen; proveedor real queda fuera del alcance.
- **Decision:** Configuré HTTPS con client-auth need en el simulador y confianza explícita entre certificados. El cliente valida hostname y servidor; PKCS12 y secretos aleatorios quedan en .local ignorada, con ACL restringida y carga por entorno.
- **Por que:** Demostrar el contrato de seguridad local sin credenciales en Git.
- **Consecuencias y trade-offs:** Certificados autofirmados de desarrollo, 30 dias; archivos locales no sustituyen un vault, cifrado de volumen ni rotacion productiva.
- **Donde se ve:** RciConfiguration, application-simulator.yml, scripts.

### D-17 Datos sensibles y errores
- **Tema:** seguridad
- **Contexto:** Fuera de DB solo deben mostrarse ultimos cuatro digitos; documento no va a logs.
- **Alternativas consideradas:** Devolver DTO del dominio filtra datos; log de excepcion SQL puede mostrar parametros.
- **Decision:** Creé DTOs con cuentas enmascaradas y toString protegido. No registro access logs, cuerpos ni encabezados sensibles; los errores usan código/mensaje y el diagnóstico interno incluye tipo/origen, no mensajes del driver.
- **Por que:** Proteccion desde el diseno, incluidos fallos inesperados.
- **Consecuencias y trade-offs:** Se pierde detalle del error SQL en logs; investigar con identificador y origen en entorno controlado.
- **Donde se ve:** BankController.TransferView, ApiErrors, registros de dominio.

### D-18 Simulador persistente sin endpoints administrativos
- **Tema:** integracion
- **Contexto:** Hay que reproducir lentitud, 503, timeout y 409.
- **Alternativas consideradas:** Mock en memoria pierde deduplicacion al reiniciar; configurar fallos desde endpoints agrega superficie no pedida.
- **Decision:** Separé el perfil simulator y su DB; los bancos sintéticos 9001/9002/9003/9004/9005/9007 seleccionan escenarios sin endpoints adicionales.
- **Por que:** Fallos reproducibles usando el mismo cliente TLS y los dos endpoints del contrato.
- **Consecuencias y trade-offs:** No reproduce una RCI real completa. Maven verifica el cliente contra el contrato HTTP/JSON; Test-Runtime.ps1 prueba también mTLS real, fallos y reinicio del simulador mediante el JAR.
- **Donde se ve:** RciSimulator, RciApiKeyFilter, README.md.

### D-19 Documentacion y commits incrementales
- **Tema:** proceso
- **Contexto:** La sustentacion exige explicar decisiones y adaptar el servicio.
- **Alternativas consideradas:** Un commit gigante oculta evolucion; microservicios y generadores adicionales dificultan entender una prueba pequena.
- **Decision:** Separé commits por base, funcionalidad, integración, pruebas y documentación; dejé una guía concreta y excluí secretos y datos locales.
- **Por que:** Trazabilidad y revision de responsabilidades.
- **Consecuencias y trade-offs:** La historia es local; no se hace push sin solicitarlo.
- **Donde se ve:** Historial Git, GUIA-EXTENSION.md.

### D-20 Verificar el plan, no confiar solo en el indice
- **Tema:** rendimiento
- **Contexto:** La semilla midio 25,40 ms, pero dos millones de filas dieron 766,10 ms y violaron el presupuesto.
- **Alternativas consideradas:** Aumentar memoria/cache oculta trabajo excesivo; cambiar de DB sin medir posterga diagnostico.
- **Decision:** Inspeccioné EXPLAIN ANALYZE y evité ordenar 151.903 filas: usé el prefijo constante del índice en ORDER BY y una sola cota superior, la del cursor.
- **Por que:** El plan corregido lee 201 filas; 80 paginas consecutivas midieron p95 45,92 ms.
- **Consecuencias y trade-offs:** Particularidad del optimizador H2 documentada; no cambia orden visible. La frontera inicial usa id minimo para mantener limite temporal exclusivo. Verificar de nuevo en PostgreSQL y bajo trafico mixto.
- **Donde se ve:** R2dbcBankLedger.movements, MovementService, scripts de rendimiento, INCIDENTE.md.

### D-21 Segregar los puertos de persistencia
- **Tema:** arquitectura
- **Contexto:** MovementService dependía de una interfaz que también exponía débitos, reversión y despacho, aunque solo necesitaba consultas.
- **Alternativas consideradas:** Mantener BankLedger único es cómodo pero amplía el acoplamiento; separar repositorios físicos por entidad duplicaría composición sin resolver por sí mismo los límites del caso de uso.
- **Decisión:** Dividí el contrato en TransferLedger, MovementQueries y TransferQueue. BankLedger solo los compone para R2dbcBankLedger.
- **Por qué:** Cada consumidor depende de las operaciones que realmente usa: libro, consulta o cola. Refuerza ISP sin cambiar las transacciones ni crear más entidades.
- **Consecuencias y trade-offs:** Hay tres interfaces pequeñas adicionales. Mantengo un adaptador SQL porque comparte motor y unidad transaccional; la separación es del contrato, no una excusa para fragmentar el libro.
- **Dónde se ve:** application/port, constructores de los tres casos de uso, BankConfiguration y RciConfiguration. Las 224 pruebas pasan tras el cambio.

### D-22 Pruebas por nivel, con oráculos del negocio
- **Tema:** pruebas
- **Contexto:** Necesito comprobar caminos válidos e inválidos, pero un mock de persistencia no demuestra atomicidad.
- **Alternativas consideradas:** Solo pruebas HTTP son lentas y localizan mal el fallo; solo Mockito puede ocultar errores SQL, aislamiento y rollback.
- **Decisión:** Usé JUnit 5, Mockito y StepVerifier para unidades/contrato, H2 con TransactionalOperator para el libro y una aplicación WebFlux real en puerto aleatorio para el flujo público.
- **Por qué:** Uso las ocho cuentas y doce movimientos reales del enunciado. Compruebo efectos persistidos, no solo llamadas: saldo, GMF separado, estados, movimientos y ausencia de duplicación.
- **Consecuencias y trade-offs:** Las bases son efímeras y no requieren Docker ni certificados. En unidades controlo puertos; en integración uso SQL real. No afirmo 100% de cobertura ni infinitos escenarios.
- **Dónde se ve:** src/test/java/co/com/cordillera, TestData y BankLedgerIntegrationTest; README documenta `.\mvnw.cmd test`.

### D-23 Reloj inyectable y tiempo virtual
- **Tema:** diseño
- **Contexto:** El día bancario, la expiración del cursor, la cuota por minuto y los timeouts deben poder probarse sin sleeps.
- **Alternativas consideradas:** Esperar al reloj real hace las pruebas lentas/inestables; un estado global de tiempo de prueba contaminaría otras ejecuciones.
- **Decisión:** Inyecté Clock también en ClientAdmissionFilter; producción sigue usando Clock.systemUTC(). En pruebas fijo o avanzo el reloj y uso tiempo virtual de Reactor para timeouts.
- **Por qué:** Puedo verificar la solicitud 121, los límites de fecha y los 12 segundos exactos sin esperar realmente.
- **Consecuencias y trade-offs:** La prueba de aplicación avanza un segundo después del registro porque la frontera del historial es exclusiva; cambiar esa expectativa habría debilitado la garantía de la descarga.
- **Dónde se ve:** BankConfiguration.bankClock, ClientAdmissionFilterTest, RciWebClientTest y BankApplicationIntegrationTest.

### D-24 JSON estricto y respuestas limitadas
- **Tema:** seguridad
- **Contexto:** valor es un entero, no un texto ni un decimal; la RCI y los canales no deben consumir memoria sin límite.
- **Alternativas consideradas:** La coerción por defecto facilita clientes ambiguos pero acepta datos fuera del contrato; una validación manual de cada token duplicaría los codecs.
- **Decisión:** Desactivé coerción escalar/float-a-entero y rechacé propiedades desconocidas. Acoté los buffers del banco a 32 KB y los del cliente RCI a 16 KB.
- **Por qué:** Los errores se detectan en la frontera y no llegan como un valor aparentemente válido al libro.
- **Consecuencias y trade-offs:** Un cliente que envíe campos extras debe corregir su solicitud; no hago una aceptación silenciosa. La validación monetaria del dominio sigue siendo necesaria.
- **Dónde se ve:** application.yml, RciConfiguration, BankControllerTest y TransferOrderTest.

### D-25 Verificar el artefacto desplegable, no solo el contexto de pruebas
- **Tema:** pruebas
- **Contexto:** Un build correcto y un WebClient con transporte controlado no prueban que el JAR arranque con sus certificados y archivos persistentes.
- **Alternativas consideradas:** Un checklist manual es difícil de repetir; meter todos los escenarios lentos y certificados en las unitarias exige configuración local para cualquier cambio.
- **Decisión:** Agregué Test-Runtime.ps1 y cuatro archivos de flujos con node:test. Inician el JAR real del banco/RCI, esperan inicio, prueban las fronteras HTTP/mTLS, reinician ambos y limpian solo sus recursos.
- **Por qué:** Puedo reproducir despliegue local, errores de identidad, deduplicación, reversión y persistencia sin mocks ni alterar los datos habituales. No necesito paquetes npm.
- **Consecuencias y trade-offs:** Esta comprobación adicional necesita Node.js 22+, certificados inicializados y aproximadamente un minuto. No sustituye las 224 pruebas Maven independientes. Debe ejecutarse fuera del mantenimiento real del simulador.
- **Dónde se ve:** scripts/Test-Runtime.ps1 y scripts/runtime; seis flujos pasan, cero fallos/omitidos y código 0.

## Verificación realizada

- Compilacion Java/Maven: exit code 0.
- 38 comprobaciones funcionales HTTP y RCI real simulada con mTLS: exit code 0.
  Incluyen identidad obligatoria, aislamiento de clientes, bloqueos/retenciones,
  limites persona/empresa, decimales invalidos, cursor alterado y empate temporal,
  idempotencia concurrente, conflicto, un solo debito, redondeo, exencion,
  reversion, sobregiro concurrente, timeout despues de procesamiento y 409.
  Tambien 503, timeout antes de recepcion, respuesta de ocho segundos, validacion
  estricta de UUID/texto/descripcion/tamano, cuota exacta (solicitud 121: 429),
  reinicio de ambos procesos, replay persistido y limite simultaneo entre cuentas.
- Verificacion directa del libro en base aislada: cuatro saldos esperados,
  69 transferencias, 91 movimientos (incluidos doce migrados) y ocho ordenes RCI
  antes del ultimo escenario de concurrencia; sin duplicacion ni saldo perdido.
- POST: 60 intenciones nuevas secuenciales con RCI 503, p95 13,98 ms,
  max 19,60 ms; exit code 0. Es un presupuesto local ligero, no carga mixta.
- Medicion secuencial: semilla p95 25,40 ms; 2 M / 13 meses, recorrido de 80
  paginas p95 45,92 ms, max 66,53 ms; exit code 0.
- La corrida inicial de 2 M fallo (766,10 ms); se diagnostico y corrigio el plan.
- Docker: instalado, pero daemon no respondio a `docker info`; se ejecuto con
  H2 local. Node v22 se uso solo como cliente de verificaciones locales, no
  como dependencia del servicio. Sin UI, no se requiere Playwright.
- Ejecuté `.\mvnw.cmd test`: **224 pruebas, 0 fallos, 0 errores, 0 omitidas**,
  código 0. Incluye 28 casos de contrato RCI y 32 de integración H2/WebFlux.
  El resto comprueba dominio, casos de uso y fronteras HTTP/seguridad.
- Ejecuté además `.\mvnw.cmd verify`, sin omitir fases: repitió las 224 pruebas,
  generó el JAR ejecutable y terminó con código 0. La última repetición, con
  los tests dependiendo de los puertos segregados, terminó a las 20:55:09 -05:00.
- En concurrencia validé el saldo y límite agregado entre dos cuentas: dos
  transferencias de 5.000.000 caben exactamente; dos de 5.000.001 no. El GMF
  afecta saldo disponible, no ese límite. También probé rollback y reversión
  repetida/concurrente con efectos persistidos.
- Ejecuté `.\scripts\Test-Runtime.ps1`: seis flujos pasan, código 0, sin fallos
  ni omitidos. Usó el JAR con H2 en archivo y RCI real simulada por HTTPS/mTLS,
  no mocks. Verificó rechazo sin certificado/API key, 409, lentitud/503/timeouts,
  movimientos, identidad e idempotencia y persistencia tras reiniciar ambos.
- No demostré p95 bajo carga mixta ni DB global de 214 M. La prueba Maven de
  contrato usa transporte controlado; la negociación TLS sí se ejecuta en la
  comprobación adicional del JAR, no dentro de las unitarias.
- Procesos detenidos y bases de verificacion/sinteticas eliminadas. Se conserva
  solo material TLS local ignorado por Git para facilitar ejecucion; siguiente
  arranque de banco/RCI usa semillas limpias.

## Revisión de arquitectura limpia y SOLID

| Principio | Cómo lo apliqué y dónde lo revisé |
|---|---|
| SRP | Account concentra política monetaria; TransferService orquesta el libro; MovementService pagina; DispatchTransfers coordina envío. HTTP, SQL y TLS permanecen en adaptadores. |
| OCP | Puedo reemplazar RCI, fingerprint, cursores o persistencia implementando puertos sin reescribir los casos de uso. Una nueva regla del banco sí puede exigir cambiar el dominio; no prometo extensión sin modificar cualquier clase. |
| LSP | Los adaptadores preservan resultados/errores del contrato reactivo; un fallo RCI no se convierte en aceptación ni un fallo SQL en éxito. Unidades y H2 ejercitan los mismos casos de uso con distintas implementaciones. |
| ISP | TransferService recibe TransferLedger, MovementService recibe MovementQueries y DispatchTransfers recibe TransferQueue. Los consumidores ya no dependen de la interfaz compuesta BankLedger. |
| DIP | Los casos de uso reciben puertos y Clock por constructor. Solo infrastructure compone Spring, R2DBC y WebClient; el dominio no importa esos frameworks. |

No encontré una regla monetaria duplicada en el controlador ni un adaptador RCI
que debite o revierta por su cuenta. Mantengo juntos los cambios del libro para
preservar atomicidad. La cohesión no significa crear un servicio por cada método.
La dependencia reactiva de application es una decisión consciente; domain sigue
siendo Java puro.

## Contraste con el enunciado

| Requisito | Evidencia | Resultado y alcance |
|---|---|---|
| Java + WebFlux; DB relacional; ejecución local | pom.xml, BankApplication, configuración H2 y scripts | Implementado; no necesito Docker. |
| Tres endpoints y tres entidades bancarias | BankController; accounts/transfers/movements en schema.sql | Implementado. La tabla externa del simulador no amplía el modelo bancario. |
| Ocho cuentas y doce movimientos iniciales | data.sql, TestData, BankLedgerIntegrationTest | Cargados y usados; reiniciar no repite los débitos del historial. |
| Identidad, UUID obligatorio, monto entero positivo y descripción ≤ 60 | ClientAdmissionFilter, BankControllerTest, TransferOrderTest | Verificación automatizada de fronteras válidas/inválidas. |
| Cuenta propia/activa, saldo retenido y GMF | AccountTest, TransferServiceTest, integración H2 | Implementado; GMF redondeado y separado; exención respetada. |
| Límite por cliente y todas sus cuentas | dailyTotal, bloqueo por documento, pruebas concurrentes | Implementado; 10 M persona / 500 M empresa, sin contar GMF. |
| Consultas solo del dueño, sin datos sensibles | TransferService.get, MovementService.list y DTOs HTTP | Implementado; cuentas enmascaradas, documento fuera de respuestas/logs. |
| Idempotencia y solicitudes simultáneas APP/WEB | UNIQUE(documento,clave), fingerprint y bloqueo SQL | Pruebas de replay, conflicto y concurrencia; no hay doble débito. |
| Contrato RCI, banco 0047 y referencia de 16 caracteres | RciWebClientTest, secuencia persistida | 28 casos de contrato; no envío encabezado de idempotencia externo. |
| RCI lenta, 503, timeout y 409 | RciSimulator, RciWebClientTest, DispatchTransfersTest | Fallos simulables y reconciliación; los resultados inciertos quedan pendientes. |
| Finalización/reversión sin duplicar dinero | TransferService.settle, pruebas H2 | Estado, saldo y movimientos atómicos; rechazo confirmado devuelve valor y GMF. |
| mTLS, X-Api-Key y credenciales fuera de Git | RciConfiguration, perfil simulator, .gitignore y Test-Runtime.ps1 | Configurado y automatizado contra el JAR; rechaza falta de certificado y de API key. |
| Historia de 13 meses, orden y paginación definida | MovementService, cursor firmado, índice compuesto | Implementado; ventanas de hasta 31 días, 1–200 filas y desempate por id. |
| POST p95 ≤ 800 ms | Medición de 60 registros nuevos con RCI indisponible | p95 13,98 ms local; no certifica cualquier carga. |
| Movimientos p95 ≤ 300 ms y verificación no funcional | Script, 2 M/13 meses y 80 páginas consecutivas | p95 45,92 ms local; no certifica todas las cuentas bajo carga mixta ni 214 M globales. |
| Pruebas con un solo comando | README, Maven/Surefire | 224 casos pasan con `.\mvnw.cmd test`. |
| Incidente: cronología, hipótesis, causa y prevención | INCIDENTE.md; código de consulta/admisión | Analizado con líneas del registro y medición del plan. |
| Riesgos con probabilidad, impacto y mitigación | RIESGOS.md | Documentado, distinguiendo mitigación actual y trabajo productivo. |
| Guía junior para GET saldo | GUIA-EXTENSION.md | Pasos, código de caso de uso/bean/HTTP y pruebas propuestas; no implementé un cuarto endpoint. |
| Decisiones, alternativas, tres horas y commits pequeños | Este documento e historia Git | Registrado; conservo el carácter histórico de la etapa funcional. |

Mi conclusión es que las tres partes tienen implementación o entregable y
evidencia local. No convertiría esto en una promesa de disponibilidad bancaria
productiva: quedan las validaciones y acciones operativas expresamente indicadas
abajo. Tampoco afirmo que una retransmisión HTTP nunca ocurra: lo que impide
procesar dos veces es conservar la referencia y respetar la deduplicación RCI.

## Lo que dejé fuera y por qué

No agregué UI, autenticación propia, despliegue cloud, nuevos endpoints ni
entidades bancarias: no los pide la prueba. Tampoco agregué broker, outbox
separado, caché de páginas ni módulos Maven artificiales para tres casos de uso.

No integré una RCI bancaria real: contrato JSON, mTLS y flujos se comprueban
contra el contrato suministrado y el simulador local. Falta validar certificados,
rotación y revocación del entorno productivo.
No ejecuté carga mixta sobre PostgreSQL o 214 M de filas; H2 es el motor de
la entrega local y los resultados medidos se limitan a ese escenario.

## Si tuviera mas tiempo

Repetiría carga mixta representativa en PostgreSQL y acordaría gateway privado,
alertas, rotación/revocación de secretos y conciliación operacional. Extendería
las pruebas de reinicio con cortes forzados en cada ventana del protocolo.
Lo haría antes de promover este servicio a producción, no usando una
configuración local como prueba de escalabilidad.
