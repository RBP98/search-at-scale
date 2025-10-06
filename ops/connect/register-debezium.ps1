$body = Get-Content -Raw "$PSScriptRoot/debezium-postgres.json"
Invoke-RestMethod -Method Post -Uri "http://localhost:8083/connectors" -ContentType "application/json" -Body $body
Invoke-RestMethod -Method Get -Uri "http://localhost:8083/connectors"