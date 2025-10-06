# --- Config ---
$ES = "http://localhost:9200"
$READ_ALIAS  = "products_read"
$WRITE_ALIAS = "products_write"
$BLUE_INDEX  = "products_v1"  # current (source)
$GREEN_INDEX = "products_v2"  # new (target)

# Optional: set to $true to run a grpc smoke test after flipping
$DoSmokeTest = $true
$ProtoDir = Resolve-Path ".\services\search-api\src\main\proto" -ErrorAction SilentlyContinue

function Invoke-ES($method, $path, $body=$null) {
  $headers = @{ "Content-Type" = "application/json" }
  if ($null -ne $body) {
    return Invoke-RestMethod -Method $method -Uri ("$ES$path") -Headers $headers -Body $body
  } else {
    return Invoke-RestMethod -Method $method -Uri ("$ES$path") -Headers $headers
  }
}

Write-Host "`n[0] Sanity check: current aliases & counts" -ForegroundColor Cyan
Invoke-ES GET "/_cat/aliases?v" | Out-String | Write-Host
Invoke-ES GET "/$READ_ALIAS/_count?pretty" | ConvertTo-Json -Depth 10 | Write-Host
# Expect read/write -> products_v1 and ~100000 docs in the sample. :contentReference[oaicite:1]{index=1}

Write-Host "`n[1] Create GREEN index ($GREEN_INDEX) with mappings" -ForegroundColor Cyan
$createBody = @{
  settings = @{
    number_of_shards = 1
    number_of_replicas = 0
    refresh_interval = "1s"
  }
  mappings = @{
    properties = @{
      "payload.id"          = @{ type = "keyword" }
      "payload.title"       = @{ type = "text" }
      "payload.brand"       = @{
        type   = "text"
        fields = @{ keyword = @{ type = "keyword"; ignore_above = 256 } }
      }
      "payload.description" = @{ type = "text" }
      "payload.category"    = @{ type = "text" }
      "payload.price"       = @{ type = "double" }
      "payload.rating"      = @{ type = "double" }
      "payload.popularity"  = @{ type = "integer" }
    }
  }
} | ConvertTo-Json -Depth 12
Invoke-ES PUT "/$GREEN_INDEX" $createBody | Out-Null

# (Optional) quick field caps sanity check (helps catch prefix typos)
Invoke-ES GET ("/$GREEN_INDEX/_field_caps?fields=" + [uri]::EscapeDataString("payload.title,payload.brand,payload.description,payload.category")) `
| ConvertTo-Json -Depth 10 | Write-Host
# The project uses payload.* fields and checks field caps similarly. :contentReference[oaicite:2]{index=2}

Write-Host "`n[2] Reindex from BLUE ($BLUE_INDEX) -> GREEN ($GREEN_INDEX) [wait_for_completion]" -ForegroundColor Cyan
$reindexBody = @{
  source = @{ index = $BLUE_INDEX }
  dest   = @{ index = $GREEN_INDEX }
  conflicts = "proceed"
  # wait_for_completion defaults to true when using body endpoint
} | ConvertTo-Json -Depth 6
Invoke-ES POST "/_reindex" $reindexBody | ConvertTo-Json -Depth 10 | Write-Host

Write-Host "`n[3] Verify GREEN index count & spot-check a search" -ForegroundColor Cyan
Invoke-ES GET "/$GREEN_INDEX/_count?pretty" | ConvertTo-Json -Depth 10 | Write-Host

$sampleQuery = @{
  size = 1
  _source = @("payload.title","payload.brand","payload.price")
  query = @{ match = @{ "payload.title" = "nikon" } }
} | ConvertTo-Json -Depth 8
Invoke-ES POST "/$GREEN_INDEX/_search" $sampleQuery `
| ConvertTo-Json -Depth 12 | Write-Host
# This mirrors the project’s query model which expects payload.* fields. :contentReference[oaicite:3]{index=3}

Write-Host "`n[4] Atomic flip READ alias to GREEN ($GREEN_INDEX)" -ForegroundColor Cyan
$flipBody = @{
  actions = @(
    @{ remove = @{ index = $BLUE_INDEX;  alias = $READ_ALIAS } },
    @{ add    = @{ index = $GREEN_INDEX; alias = $READ_ALIAS } }
  )
} | ConvertTo-Json -Depth 8
Invoke-ES POST "/_aliases" $flipBody | Out-Null

Write-Host "`n[5] Post-flip validation: aliases & a real gRPC search (via Envoy)" -ForegroundColor Cyan
Invoke-ES GET "/_cat/aliases?v" | Out-String | Write-Host

if ($DoSmokeTest -and $ProtoDir) {
    $payload = '{"q":"Nikon","page":0,"page_size":20}'
    $tmp = New-TemporaryFile
    Set-Content -Path $tmp -Value $payload -NoNewline -Encoding UTF8

    grpcurl -plaintext -import-path $ProtoDir -proto search.proto `
    -d "@$tmp" localhost:8080 search.SearchService/Search

    Remove-Item $tmp -Force
}

Write-Host "`n[6] (Optional) Soak, then retire BLUE index:" -ForegroundColor Yellow
Write-Host "Invoke-ES DELETE '/$BLUE_INDEX'  # after verification/soak"
