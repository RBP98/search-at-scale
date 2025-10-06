Param(
[string]$OsUrl = "http://localhost:9200",
[string]$IndexVer = "products_v1",
[string]$ReadAlias = "products_read",
[string]$WriteAlias = "products_write"
)


# Wait for OpenSearch to be reachable
$maxTries = 60
for ($i=0; $i -lt $maxTries; $i++) {
try {
$resp = Invoke-WebRequest -Uri $OsUrl -UseBasicParsing -TimeoutSec 2
if ($resp.StatusCode -ge 200) { break }
} catch { Start-Sleep -Seconds 2 }
}


Write-Host "Creating index $IndexVer..."
$indexPath = Join-Path $PSScriptRoot "index.json"
Invoke-RestMethod -Method Put -Uri "$OsUrl/$IndexVer" -ContentType "application/json" -InFile $indexPath | Out-Null


Write-Host "Setting aliases..."
$aliasBody = @{ actions = @(
@{ add = @{ index=$IndexVer; alias=$ReadAlias } },
@{ add = @{ index=$IndexVer; alias=$WriteAlias } }
)} | ConvertTo-Json -Depth 5


Invoke-RestMethod -Method Post -Uri "$OsUrl/_aliases" -ContentType "application/json" -Body $aliasBody | Out-Null


Write-Host "Aliases:"
(Invoke-WebRequest -UseBasicParsing -Uri "$OsUrl/_cat/aliases?v").Content