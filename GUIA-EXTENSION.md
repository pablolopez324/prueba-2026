# Guia: agregar consulta de saldo

Esta guia no implementa el cuarto endpoint: el alcance actual son los tres del
enunciado. La extension no requiere una entidad, tabla ni repositorio nuevos.

## Contrato propuesto

`GET /v1/cuentas/{numero}/saldo`, encabezado `X-Cliente-Documento`.

200:
```json
{"saldo_contable": 1000000, "saldo_retenido": 0, "saldo_disponible": 1000000}
```

403: `{"codigo":"CUENTA_AJENA","mensaje":"La cuenta no pertenece al cliente."}`.
No distinguir cuenta inexistente de ajena. No devolver documento, titular ni
numero de cuenta completo. Una cuenta bloqueada puede consultar su saldo.

## Pasos

1. En `application`, crear `BalanceService` con un constructor que reciba
   `BankLedger`. No usar Spring, DatabaseClient ni consultas SQL en esta clase.
2. Definir un record `Balance(long saldoContable, long saldoRetenido,
   long saldoDisponible)`.
3. Implementar `Mono<Balance> get(String document, String number)` usando
   `ledger.ownedAccount(document, number)`. Si esta vacio, producir
   `BusinessException("CUENTA_AJENA", "La cuenta no pertenece al cliente.")`.
   Transformar `balance`, `held` y `balance - held`. Los tres valores vienen
   de la misma fila/lectura; no hacer tres consultas.
4. Declarar un `@Bean BalanceService` en `BankConfiguration`, que tiene el
   perfil `!simulator`, e inyectar el puerto existente.
5. Agregar el metodo `@GetMapping("/v1/cuentas/{numero}/saldo")` a
   `BankController`, con el header y path variable como en movimientos.
   Inyectar `BalanceService` por constructor. Devolver su `Mono` sin `block`,
   `subscribe`, catches genericos ni acceso directo a persistencia.
6. El filtro de admision ya cubre `/v1/`; los errores ya pasan por `ApiErrors`
   y los nombres JSON usan snake_case. No crear handlers duplicados.
7. Documentar el nuevo contrato y actualizar decisiones. Compilar:
   `.\mvnw.cmd -DskipTests package`.
8. En la etapa de pruebas, agregar casos: saldo inicial; retenciones
   (cuenta terminada en 7712: disponible 800.000); cuenta bloqueada propia;
   cuenta ajena/inexistente; saldo despues de debito y despues de reversion.
   Usar Clock fijo para flujos de transferencias, no sleeps en unitarias.

## Donde vive cada responsabilidad

| Paquete | Responsabilidad | No debe hacer |
|---|---|---|
| domain | Reglas monetarias y estados | HTTP, SQL, Spring |
| application | Orquestar reglas mediante puertos reactivos | Conocer detalles de H2, certificados o endpoints externos |
| application.port | Contratos que necesita el caso de uso | Exponer filas/objetos del driver |
| infrastructure.persistence | SQL, mapeo de filas | Decidir GMF o autorizacion sin contrato del caso de uso |
| infrastructure.http | Validar/transcribir contrato y status | Debitar cuentas o duplicar reglas |
| infrastructure.rci | Transporte, TLS, timeouts y contrato externo | Decidir saldo o revertir directamente |
| infrastructure.config | Componer dependencias | Reglas de negocio |

El dominio y los casos de uso se crean con constructores; Spring solo compone
la aplicacion. Es posible probarlos con puertos controlados y reloj fijo.
