# Publica en Kafka un pedido entregado nuevo y lo deja preparado en devoluciones.http.
#
# Por qué hace falta: las devoluciones se quedan guardadas en MongoDB, así que después de unas
# cuantas pruebas ya no quedan unidades libres en los pedidos de ejemplo (422 QUANTITY_EXCEEDED).
# Con un pedido nuevo cada vez, el camino feliz vuelve a funcionar.
#
# De paso, prueba el consumidor de la etapa 4: el pedido no se guarda por la API REST, sino
# porque "otro servicio" (este script) lo anuncia en el topic orders.delivered.
#
# Uso, con docker compose y la aplicación arrancados, desde la raíz del proyecto:
#   .\http\nuevo-pedido.ps1
# Si Windows dice que la ejecución de scripts está deshabilitada, lánzalo así:
#   powershell -ExecutionPolicy Bypass -File .\http\nuevo-pedido.ps1

$ErrorActionPreference = 'Stop'

if (-not (Get-Command docker -ErrorAction SilentlyContinue)) {
    throw 'No encuentro el comando docker. Comprueba que Docker Desktop esta instalado y en el PATH.'
}

$orderId = 'order-' + (Get-Date -Format 'yyyyMMdd-HHmmss')
$deliveredAt = (Get-Date).ToUniversalTime().AddDays(-2).ToString('yyyy-MM-ddTHH:mm:ssZ', [Globalization.CultureInfo]::InvariantCulture)

# Los textos que se envían van sin tildes a propósito: PowerShell 5 pasa el texto a docker en
# ASCII, y una "á" llegaría a Kafka como "?".
$order = [ordered]@{
    orderId       = $orderId
    customerId    = 'customer-http'
    lines         = @(
        [ordered]@{ productId = 'sku-shoes-42'; name = 'Zapatillas de running'; category = 'FOOTWEAR'
                    quantity = 1; unitPrice = [ordered]@{ amount = '59.90'; currency = 'EUR' } },
        [ordered]@{ productId = 'sku-tshirt-m'; name = 'Camiseta basica'; category = 'CLOTHING'
                    quantity = 3; unitPrice = [ordered]@{ amount = '9.99'; currency = 'EUR' } }
    )
    paymentMethod = 'CARD'
    deliveredAt   = $deliveredAt
}
$json = $order | ConvertTo-Json -Depth 5 -Compress

# Clave = id del pedido (así todos los mensajes de un pedido van a la misma partición).
"$orderId|$json" | docker exec -i returns-kafka /opt/kafka/bin/kafka-console-producer.sh `
    --bootstrap-server localhost:9092 --topic orders.delivered `
    --reader-property parse.key=true --reader-property 'key.separator=|'
if ($LASTEXITCODE -ne 0) { throw "No se ha podido publicar el pedido en Kafka. Esta arrancado docker compose?" }

# Cambia la línea "@order = ..." de devoluciones.http por el pedido nuevo. Se escribe en UTF-8
# sin BOM, para no estropear los acentos del fichero.
$httpFile = Join-Path $PSScriptRoot 'devoluciones.http'
$utf8 = New-Object System.Text.UTF8Encoding($false)
$text = [System.IO.File]::ReadAllText($httpFile, $utf8)
$text = [regex]::Replace($text, '(?m)^@order = .*$', "@order = $orderId")
[System.IO.File]::WriteAllText($httpFile, $text, $utf8)

Write-Host "Pedido $orderId publicado en orders.delivered y puesto en devoluciones.http."
Write-Host "El consumidor lo guarda en un par de segundos. Si IntelliJ tiene el fichero abierto, recargalo."
