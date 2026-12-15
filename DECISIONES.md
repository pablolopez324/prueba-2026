# Registro de decisiones — DS-BE-20261119-s6ze

Inicio: 2026-12-14 19:21 -05:00 · Fin funcional de la Parte 1: 2026-12-14 19:47 -05:00 · Fin de esta etapa: 2026-12-14 20:06 -05:00

Esta entrega se construye por etapas: funcionalidad primero, pruebas unitarias y
de contrato despues, por indicacion del solicitante. No se declara completa la
prueba tecnica mientras falten esas pruebas.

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
- **Contexto:** El solicitante exige Java y WebFlux; Java 17 esta disponible localmente.
- **Alternativas consideradas:** MVC/JDBC es sencillo pero bloqueante; WebFlux/R2DBC mantiene el flujo reactivo.
- **Decision:** WebFlux, Reactor, WebClient y R2DBC; Maven Wrapper.
- **Por que:** Evitar bloquear event loops, especialmente ante RCI lenta.
- **Consecuencias y trade-offs:** Mayor cuidado con transacciones reactivas; sin JPA ni llamadas block().
- **Donde se ve:** pom.xml, BankApplication.java.

### D-02 Monolito modular con puertos y adaptadores
- **Tema:** arquitectura
- **Contexto:** Solo tres entidades y tres endpoints.
- **Alternativas consideradas:** Microservicios agregan operacion; capas acopladas al framework dificultan aislar reglas.
- **Decision:** Dominio Java, casos de uso y puertos; adaptadores HTTP, SQL y RCI.
- **Por que:** Bajo acoplamiento sin crear modulos Maven o servicios innecesarios.
- **Consecuencias y trade-offs:** Se comparte proceso; separacion por paquetes e interfaces.
- **Donde se ve:** paquetes domain, application, infrastructure.

### D-03 Base relacional local persistente
- **Tema:** datos
- **Contexto:** Ejecucion local sin depender de un servidor instalado.
- **Alternativas consideradas:** PostgreSQL es preferible en produccion; H2 en memoria pierde el estado al reiniciar.
- **Decision:** H2 en archivo con R2DBC, restricciones e indices SQL; semillas no destructivas.
- **Por que:** Permite ejecutar y demostrar persistencia con Java solamente.
- **Consecuencias y trade-offs:** Una instancia por archivo; no afirmar escalabilidad de produccion con H2. Migrar SQL y validar planes/bloqueos en PostgreSQL antes de operar el banco.
- **Donde se ve:** application.yml, schema.sql, data.sql.

### D-04 Pruebas automatizadas aplazadas, no omitidas del alcance final
- **Tema:** proceso
- **Contexto:** Se solicita concentrarse primero en lo funcional.
- **Alternativas consideradas:** Implementar toda la bateria ahora; entregar sin verificar.
- **Decision:** Compilar y verificar flujos reales ahora; unitarias y contrato en segunda etapa.
- **Por que:** Respetar la secuencia solicitada sin afirmar calidad no demostrada.
- **Consecuencias y trade-offs:** No satisface todavia el criterio final del enunciado.
- **Donde se ve:** README.md, seccion de validacion.

### D-05 Transaccion y bloqueo por cliente
- **Tema:** datos
- **Contexto:** App y web pueden transferir simultaneamente desde cuentas distintas.
- **Alternativas consideradas:** Bloquear solo origen protege saldo, no limite entre cuentas; un mutex Java no protege otros procesos.
- **Decision:** Bloquear todas las cuentas del documento, ordenadas por numero, y leer cupo bajo ese bloqueo. Grabar transferencia, saldo y movimientos en una transaccion reactiva.
- **Por que:** La unidad de concurrencia del limite es el cliente, no la cuenta.
- **Consecuencias y trade-offs:** Escrituras del mismo cliente se serializan; clientes distintos no comparten ese bloqueo. Reversion usa el mismo orden.
- **Donde se ve:** TransferService, BankLedger.lockCustomerAccounts, R2dbcBankLedger.

### D-06 Dinero entero y GMF sin desbordamiento
- **Tema:** diseno
- **Contexto:** Pesos enteros, 4 por mil redondeado; saldo retenido no disponible.
- **Alternativas consideradas:** double introduce errores; BigDecimal en cada columna es innecesario para pesos enteros.
- **Decision:** long, cociente/resto para GMF, comparaciones por diferencia para no sumar valores que desborden.
- **Por que:** Exactitud; 1.234.567 genera 4.938; una cuenta exenta genera cero.
- **Consecuencias y trade-offs:** API soporta enteros de 64 bits; no admite decimales ni coercion de floats.
- **Donde se ve:** Account, TransferOrder, configuracion Jackson.

### D-07 Idempotencia persistente por cliente
- **Tema:** patron
- **Contexto:** El canal reintenta con la misma clave; puede haber solicitudes simultaneas.
- **Alternativas consideradas:** Cache pierde claves al reiniciar; comparar solo monto no detecta cambios de destinatario.
- **Decision:** UNIQUE(documento, clave), UUID y SHA-256 del cuerpo canonico de seis campos. Repeticion devuelve mismo id/estado actual; cuerpo distinto produce 409.
- **Por que:** No debitar dos veces; el bloqueo por cliente ordena solicitudes concurrentes.
- **Consecuencias y trade-offs:** No se expiran claves; requiere retencion y gestion de crecimiento. Claves no se consumen cuando la transaccion falla.
- **Donde se ve:** transfers, RequestFingerprint, TransferService.register.

### D-08 Fila de transferencia como cola durable
- **Tema:** patron
- **Contexto:** RCI p50 900 ms ya supera POST p95 800 ms.
- **Alternativas consideradas:** Enviar dentro del POST viola presupuesto; cola en memoria pierde trabajo; broker/outbox separado agrega infraestructura y otra entidad.
- **Decision:** POST responde 202 EN_PROCESO despues del commit. transfers es el registro de trabajo pendiente; worker periodico lo recupera.
- **Por que:** Registro local rapido sin perder la intencion de envio.
- **Consecuencias y trade-offs:** Consistencia eventual; cliente consulta GET; cola y antiguedad deben monitorearse.
- **Donde se ve:** BankController, DispatchTransfers, TransferWorker.

### D-09 Referencia inmutable y reconciliacion
- **Tema:** integracion
- **Contexto:** Timeout no permite saber si se envio dinero; RCI no usa Idempotency-Key.
- **Alternativas consideradas:** Reintentar con nueva referencia duplica dinero; revertir por timeout puede devolver dinero ya enviado.
- **Decision:** Referencia CRD + secuencia de 13 digitos, persistida antes de I/O. GET primero; solo 404 permite POST con la misma referencia; 409 queda pendiente y vuelve a consultar.
- **Por que:** Se usa la deduplicacion del contrato externo, no se promete un transporte exactly-once.
- **Consecuencias y trade-offs:** Puede retransmitirse la misma orden HTTP, nunca procesarse de nuevo bajo el contrato de unicidad. No restaurar secuencias hacia atras.
- **Donde se ve:** RciWebClient, rci_reference.

### D-10 Rechazo y reversion atomicos
- **Tema:** diseno
- **Contexto:** El valor y GMF deben regresar si RCI rechaza.
- **Alternativas consideradas:** Compensar sin transaccion puede dejar media reversion; reembolso por cualquier fallo confunde indisponibilidad con rechazo.
- **Decision:** Solo rechazo confirmado revierte; movimientos REVERSO_TRANSFERENCIA y REVERSO_GMF positivos, misma referencia. Estado y saldo se actualizan juntos.
- **Por que:** Una segunda finalizacion recarga estado y no repite movimientos.
- **Consecuencias y trade-offs:** Motivo publico normalizado RECHAZADA_POR_RCI para evitar filtrar texto externo sensible.
- **Donde se ve:** TransferService.settle, restricciones de movements.

### D-11 Timeouts, leases y backoff
- **Tema:** rendimiento
- **Contexto:** Picos externos de ocho segundos, 503 y procesos que pueden caer.
- **Alternativas consideradas:** Espera ilimitada agota recursos; reintento inmediato genera tormenta.
- **Decision:** Conexion 2 s, handshake 3 s, lectura 10 s y operacion 12 s; cuatro llamadas paralelas, lotes de ocho; lease 45 s; backoff 5–300 s con jitter.
- **Por que:** GET+POST acotados quedan dentro del lease y fuera de transacciones SQL.
- **Consecuencias y trade-offs:** No hay circuit breaker distribuido; lease limita la recuperacion tras caida. Se evita mantenimiento domingo 00–02 Bogota.
- **Donde se ve:** RciConfiguration, DispatchTransfers, pending/claim/retryLater.

### D-12 Limite de reintentos automaticos
- **Tema:** riesgo
- **Contexto:** RCI garantiza referencia unica solo 90 dias.
- **Alternativas consideradas:** Reintentar indefinidamente puede duplicar tras vencer unicidad; rechazar por antiguedad puede devolver dinero ya enviado.
- **Decision:** Solo se despachan automaticamente operaciones de hasta siete dias; las mas antiguas siguen EN_PROCESO para conciliacion manual.
- **Por que:** Margen amplio frente a 90 dias sin inventar una respuesta externa.
- **Consecuencias y trade-offs:** Se requiere alerta y procedimiento operacional antes de produccion; el estado pendiente no es un rechazo.
- **Donde se ve:** DispatchTransfers.tick, RIESGOS.md.

### D-13 Paginacion por cursor y rangos
- **Tema:** rendimiento
- **Contexto:** Incidente por OFFSET sobre cuentas de hasta dos millones de movimientos.
- **Alternativas consideradas:** OFFSET es comodo pero relee prefijos; streaming ilimitado ocupa recursos sin aislamiento.
- **Decision:** Keyset por fecha/id DESC; proyeccion de cinco columnas; indice cuenta/fecha/id; rango maximo 31 dias dentro de 13 meses; tamano hasta 200; sin COUNT.
- **Por que:** El costo no debe crecer con numero de pagina.
- **Consecuencias y trade-offs:** Sin salto a pagina arbitraria; ERP recorre ventanas mensuales con cursor.
- **Donde se ve:** MovementService, R2dbcBankLedger.movements, INCIDENTE.md.

### D-14 Cursor firmado y ventana cerrada
- **Tema:** seguridad
- **Contexto:** Cursor del cliente no debe modificar alcance ni revelar cuenta/documento.
- **Alternativas consideradas:** Base64 de cuenta/fecha no es seguro; guardar cada cursor requiere estado adicional.
- **Decision:** Payload con alcance HMAC, filtros, ultimo par fecha/id y vencimiento de 15 min; firma HMAC-SHA256 y comparacion constante. Frontera superior al inicio.
- **Por que:** Cursor autocontenido sin datos sensibles en claro; solo se usa para la cuenta/cliente autorizados.
- **Consecuencias y trade-offs:** Expiracion exige reiniciar ventana; no es snapshot MVCC de importaciones retroactivas. El secreto debe persistir entre reinicios.
- **Donde se ve:** SignedPageCursors, MovementService.

### D-15 Cuotas y aislamiento de recursos
- **Tema:** operacion
- **Contexto:** Un ERP no puede agotar todo el servicio.
- **Alternativas consideradas:** Aumentar pool agrava la saturacion; cache de paginas distintas tiene bajo acierto.
- **Decision:** 120 solicitudes/min por cliente, cuatro en vuelo por cliente, 128 globales; mapa acotado; pool SQL 12 con espera maxima 2 s; pool RCI separado.
- **Por que:** Admision antes de SQL y limites explicitos 429/503, sin colas ilimitadas.
- **Consecuencias y trade-offs:** Cuota en memoria por instancia; en produccion debe centralizarla el gateway. Presupuestos p95 requieren carga real, no solo limites configurados.
- **Donde se ve:** ClientAdmissionFilter, application.yml, RciConfiguration.

### D-16 TLS mutuo y secretos locales
- **Tema:** seguridad
- **Contexto:** RCI exige certificado de cliente y API key; no deben versionarse.
- **Alternativas consideradas:** HTTP o trust-all simplifican demo pero incumplen; proveedor real queda fuera del alcance.
- **Decision:** Simulador HTTPS con client-auth need, confianza explicita entre certificados; cliente valida hostname y servidor. Material PKCS12 y valores aleatorios en .local ignorada, ACL restringida, carga por entorno.
- **Por que:** Demostrar el contrato de seguridad local sin credenciales en Git.
- **Consecuencias y trade-offs:** Certificados autofirmados de desarrollo, 30 dias; archivos locales no sustituyen un vault, cifrado de volumen ni rotacion productiva.
- **Donde se ve:** RciConfiguration, application-simulator.yml, scripts.

### D-17 Datos sensibles y errores
- **Tema:** seguridad
- **Contexto:** Fuera de DB solo deben mostrarse ultimos cuatro digitos; documento no va a logs.
- **Alternativas consideradas:** Devolver DTO del dominio filtra datos; log de excepcion SQL puede mostrar parametros.
- **Decision:** DTOs explicitos con cuentas enmascaradas; registros con toString redacted; sin access log, cuerpos o headers; errores codigo/mensaje y diagnostico de tipo/origen sin mensajes de driver.
- **Por que:** Proteccion desde el diseno, incluidos fallos inesperados.
- **Consecuencias y trade-offs:** Se pierde detalle del error SQL en logs; investigar con identificador y origen en entorno controlado.
- **Donde se ve:** BankController.TransferView, ApiErrors, registros de dominio.

### D-18 Simulador persistente sin endpoints administrativos
- **Tema:** integracion
- **Contexto:** Hay que reproducir lentitud, 503, timeout y 409.
- **Alternativas consideradas:** Mock en memoria pierde deduplicacion al reiniciar; configurar fallos desde endpoints agrega superficie no pedida.
- **Decision:** Perfil simulator en proceso separado, DB propia; bancos sinteticos 9001/9002/9003/9004/9005/9007 seleccionan escenarios.
- **Por que:** Fallos reproducibles usando el mismo cliente TLS y los dos endpoints del contrato.
- **Consecuencias y trade-offs:** No simula todos los comportamientos de RCI real; falta prueba automatizada de contrato en la segunda etapa.
- **Donde se ve:** RciSimulator, RciApiKeyFilter, README.md.

### D-19 Documentacion y commits incrementales
- **Tema:** proceso
- **Contexto:** La sustentacion exige explicar decisiones y adaptar el servicio.
- **Alternativas consideradas:** Un commit gigante oculta evolucion; microservicios y generadores adicionales dificultan entender una prueba pequena.
- **Decision:** Commits por base, funcionalidad, integracion y documentacion; guia concreta de extension; sin commit automatico de secretos ni archivos locales.
- **Por que:** Trazabilidad y revision de responsabilidades.
- **Consecuencias y trade-offs:** La historia es local; no se hace push sin solicitarlo.
- **Donde se ve:** Historial Git, GUIA-EXTENSION.md.

### D-20 Verificar el plan, no confiar solo en el indice
- **Tema:** rendimiento
- **Contexto:** La semilla midio 25,40 ms, pero dos millones de filas dieron 766,10 ms y violaron el presupuesto.
- **Alternativas consideradas:** Aumentar memoria/cache oculta trabajo excesivo; cambiar de DB sin medir posterga diagnostico.
- **Decision:** Inspeccionar EXPLAIN ANALYZE: evitar ordenamiento de 151.903 filas usando el prefijo constante de indice en ORDER BY y una sola cota superior, la del cursor.
- **Por que:** El plan corregido lee 201 filas; 80 paginas consecutivas midieron p95 45,92 ms.
- **Consecuencias y trade-offs:** Particularidad del optimizador H2 documentada; no cambia orden visible. La frontera inicial usa id minimo para mantener limite temporal exclusivo. Verificar de nuevo en PostgreSQL y bajo trafico mixto.
- **Donde se ve:** R2dbcBankLedger.movements, MovementService, scripts de rendimiento, INCIDENTE.md.

## Verificacion realizada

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
- No se ejecutaron suites unitarias ni de contrato porque estan aplazadas.
  No se demostro p95 POST bajo carga mixta ni DB global de 214 M.
- Procesos detenidos y bases de verificacion/sinteticas eliminadas. Se conserva
  solo material TLS local ignorado por Git para facilitar ejecucion; siguiente
  arranque de banco/RCI usa semillas limpias.

## Lo que deje fuera y por que

Pruebas unitarias y de contrato: segunda etapa solicitada. Sin UI, autenticacion
real ni despliegue cloud: fuera del enunciado.

## Si tuviera mas tiempo

Completar pruebas automatizadas y verificar carga mixta representativa en
PostgreSQL. Incorporar gateway privado, alertas y conciliacion operacional.
