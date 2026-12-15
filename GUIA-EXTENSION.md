# Guia: agregar consulta de saldo

Dejé esta guía para que quien llegue al proyecto pueda agregar la consulta de
saldo sin poner SQL en el controlador ni repetir las reglas del banco. Es una
extensión propuesta: la entrega actual conserva los tres endpoints obligatorios.
No hace falta una entidad, tabla ni repositorio nuevos.

## Contrato propuesto

`GET /v1/cuentas/{numero}/saldo`, encabezado `X-Cliente-Documento`.

200:
```json
{"saldo_contable": 1000000, "saldo_retenido": 0, "saldo_disponible": 1000000}
```

403: `{"codigo":"CUENTA_AJENA","mensaje":"La cuenta no pertenece al cliente."}`.
No distinguir cuenta inexistente de ajena. No devolver documento, titular ni
numero de cuenta completo. Una cuenta bloqueada puede consultar su saldo.

## 1. Ubicar lo que ya existe

- [Account](src/main/java/co/com/cordillera/domain/Account.java) tiene balance y
  held. No calcules GMF para consultar: disponible es contable menos retenido.
- [MovementQueries](src/main/java/co/com/cordillera/application/port/MovementQueries.java)
  ya expone `ownedAccount(document, number)`. Devuelve una fila propia o vacío;
  no expone débitos ni despacho.
- [R2dbcBankLedger](src/main/java/co/com/cordillera/infrastructure/persistence/R2dbcBankLedger.java)
  implementa esa consulta con ambos filtros. No necesitas agregar SQL.
- [BankConfiguration](src/main/java/co/com/cordillera/infrastructure/config/BankConfiguration.java)
  compone los casos de uso; [BankController](src/main/java/co/com/cordillera/infrastructure/http/BankController.java)
  contiene las rutas del banco.

No uses el puerto compuesto BankLedger para una consulta nueva. Reutiliza el
puerto de lectura y no llames `lockCustomerAccounts`: aquí no hay una escritura.

## 2. Crear el caso de uso

Crear `src/main/java/co/com/cordillera/application/BalanceService.java`:

```java
package co.com.cordillera.application;

import co.com.cordillera.application.port.MovementQueries;
import co.com.cordillera.domain.BusinessException;
import reactor.core.publisher.Mono;

public final class BalanceService {
    public record Balance(long saldoContable, long saldoRetenido, long saldoDisponible) { }

    private final MovementQueries ledger;

    public BalanceService(MovementQueries ledger) {
        this.ledger = ledger;
    }

    public Mono<Balance> get(String document, String number) {
        return ledger.ownedAccount(document, number)
                .switchIfEmpty(Mono.error(new BusinessException("CUENTA_AJENA",
                        "La cuenta no pertenece al cliente.")))
                .map(account -> new Balance(account.balance(), account.held(),
                        account.balance() - account.held()));
    }
}
```

Los tres valores salen de una misma lectura; hacer tres consultas podría
mezclar momentos distintos. No valides ACTIVA: una cuenta bloqueada propia
puede consultar saldo. No conviertas un error SQL en saldo cero.

## 3. Componer la dependencia

Agregar el import de BalanceService y este método dentro de BankConfiguration:

```java
@Bean
BalanceService balanceService(MovementQueries ledger) {
    return new BalanceService(ledger);
}
```

El archivo ya importa MovementQueries y tiene perfil `!simulator`. No agregues
`@Service` al caso de uso ni otro bean de persistencia: Spring encontrará el
adaptador existente a través del puerto.

## 4. Agregar la ruta HTTP

En BankController, importar BalanceService y agregar `private final
BalanceService balances;`. Reemplazar el constructor actual, conservando las
otras dos dependencias:

```java
public BankController(TransferService transfers, MovementService movements,
                      BalanceService balances) {
    this.transfers = transfers;
    this.movements = movements;
    this.balances = balances;
}
```

Agregar el DTO y el método dentro de la clase:

```java
public record BalanceView(long saldoContable, long saldoRetenido, long saldoDisponible) { }

@GetMapping("/v1/cuentas/{numero}/saldo")
public Mono<BalanceView> balance(@RequestHeader("X-Cliente-Documento") String document,
                                 @PathVariable String numero) {
    return balances.get(document, numero)
            .map(balance -> new BalanceView(balance.saldoContable(),
                    balance.saldoRetenido(), balance.saldoDisponible()));
}
```

Los imports de las anotaciones y Mono ya existen. Jackson transforma los
nombres a snake_case. El DTO no contiene cuenta, titular ni documento.
ClientAdmissionFilter ya cubre `/v1/` y ApiErrors traduce CUENTA_AJENA a 403;
no dupliques filtros ni handlers. No uses `block()`, `subscribe()` ni catches
genéricos.

## 5. Actualizar y añadir pruebas

Crear BalanceServiceTest en el paquete de pruebas application, usando Mockito
para MovementQueries y StepVerifier para consumir el resultado. Las cuentas
están en [TestData](src/test/java/co/com/cordillera/support/TestData.java):

| Caso | Resultado que debe comprobar el test |
|---|---|
| Laura, cuenta terminada en 3344 | 1.000.000 contable, 0 retenido y 1.000.000 disponible. |
| Andrés, cuenta terminada en 7712 | 5.000.000 contable, 4.200.000 retenido y 800.000 disponible. |
| Jorge, cuenta bloqueada propia | Consulta válida; no exige estado ACTIVA. |
| Cuenta ajena o inexistente | El mismo error CUENTA_AJENA; no revela existencia. |
| Error del puerto | Se propaga; nunca retorna una respuesta con ceros. |

Ejemplo de la prueba que detecta ignorar retenciones:

```java
@Test
void retainedMoneyIsNotAvailable() {
    MovementQueries ledger = mock(MovementQueries.class);
    Account account = TestData.ACCOUNTS.get(2);
    when(ledger.ownedAccount(account.document(), account.number()))
            .thenReturn(Mono.just(account));

    StepVerifier.create(new BalanceService(ledger).get(account.document(), account.number()))
            .expectNext(new BalanceService.Balance(5_000_000, 4_200_000, 800_000))
            .verifyComplete();
}
```

Importar Account, MovementQueries, TestData, Mono, StepVerifier, `Test` de
JUnit 5 y los estáticos `mock`/`when` de Mockito.

En BankControllerTest, registrar un mock BalanceService y pasarlo como tercer
argumento donde se construye BankController. Añadir casos HTTP de 200 con los
tres campos, falta de identidad 400 y cuenta ajena/inexistente 403. No borres las
pruebas de transferencias y movimientos por haber cambiado el constructor.

En BankApplicationIntegrationTest añadir una consulta de saldo después del
POST: 749.000 contable/disponible en la cuenta inicial de Laura y 0 retenido.
En las pruebas H2, comprobar además saldo después de una reversión confirmada.
Eso verifica que el endpoint lee el libro real, no un cálculo desconectado.

## 6. Ejecutar y comprobar

Primero los tests directamente afectados y después la construcción completa:

```powershell
.\mvnw.cmd '-Dtest=BalanceServiceTest,BankControllerTest,BankApplicationIntegrationTest' test
.\mvnw.cmd verify
```

Con el banco ejecutándose, consultar una cuenta propia:

```powershell
Invoke-RestMethod -Uri 'http://127.0.0.1:8080/v1/cuentas/10020007712/saldo' `
  -Headers @{ 'X-Cliente-Documento' = 'CC 71234987' }
```

Debe devolver 5.000.000/4.200.000/800.000 si esa cuenta conserva la semilla.
La base local persiste: si ya tiene transferencias, comprobar el saldo del libro,
no restaurar datos para forzar el ejemplo. Cambiar el documento por el de otro
cliente debe producir 403 sin datos de la cuenta.

Actualizar README con el contrato y DECISIONES con la elección de puerto,
autorización y pruebas. Separaría commits para caso de uso, ruta/pruebas y
documentación. Esta guía es código propuesto; no afirma que la extensión ya esté
implementada ni probada en la entrega actual.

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

Mantendría esa dirección de dependencias en la extensión. El dominio y los
casos de uso se crean con constructores; Spring solo compone la aplicación.
La consulta de saldo no necesita Clock. Para pruebas que incluyan transferencias
sí reutilizaría el reloj controlado, sin sleeps.
