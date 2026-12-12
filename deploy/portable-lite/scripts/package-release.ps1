param(
    [string]$Tag = "v20261211",
    [string]$OutputDirectory
)

$ErrorActionPreference = "Stop"

$scriptRoot = Split-Path -Parent $MyInvocation.MyCommand.Path
$portableRoot = Split-Path -Parent $scriptRoot
$repoRoot = Split-Path -Parent (Split-Path -Parent $portableRoot)
$workspaceRoot = Split-Path -Parent $repoRoot
$frontendRoot = Join-Path $workspaceRoot "md-platform-frontends"

if (-not $OutputDirectory) {
    $OutputDirectory = Join-Path $repoRoot ".tmp\releases"
}

$packageName = "md-platform-app-$Tag"
$stageRoot = Join-Path $OutputDirectory "stage-$Tag"
$packageRoot = Join-Path $stageRoot $packageName
$archivePath = Join-Path $OutputDirectory "$packageName.tar.gz"

if (Test-Path -LiteralPath $stageRoot) {
    Remove-Item -LiteralPath $stageRoot -Recurse -Force
}
New-Item -ItemType Directory -Force -Path $packageRoot, $OutputDirectory | Out-Null

$directories = @(
    "artifacts/jars",
    "frontend/html",
    "docker",
    "k8s",
    "scripts"
)
foreach ($directory in $directories) {
    New-Item -ItemType Directory -Force -Path (Join-Path $packageRoot $directory) | Out-Null
}

Copy-Item -Path (Join-Path $portableRoot "README.md") -Destination $packageRoot -Force
Copy-Item -Path (Join-Path $portableRoot "config\runtime.env.example") -Destination (Join-Path $packageRoot "config") -Force
Copy-Item -Path (Join-Path $portableRoot "docker\*") -Destination (Join-Path $packageRoot "docker") -Force
Copy-Item -Path (Join-Path $portableRoot "scripts\*.sh") -Destination (Join-Path $packageRoot "scripts") -Force

$jars = @{
    "md-iam.jar" = "md-iam\target\md-iam-0.0.1-SNAPSHOT.jar"
    "md-gateway.jar" = "md-gateway\target\md-gateway-0.0.1-SNAPSHOT.jar"
    "md-agent-platform.jar" = "agent-platform\md-agent-bootstrap\target\md-agent-bootstrap-0.0.1-SNAPSHOT.jar"
    "md-personnel-platform.jar" = "personnel-platform\md-personnel-bootstrap\target\md-personnel-bootstrap-0.0.1-SNAPSHOT.jar"
}
foreach ($entry in $jars.GetEnumerator()) {
    $source = Join-Path $repoRoot $entry.Value
    if (-not (Test-Path -LiteralPath $source)) {
        throw "Missing JAR: $source"
    }
    Copy-Item -LiteralPath $source -Destination (Join-Path $packageRoot "artifacts\jars\$($entry.Key)") -Force
}

$frontendDist = Join-Path $frontendRoot "md-portal-homepage\dist"
$htmlRoot = Join-Path $packageRoot "frontend\html"
Copy-Item -Path (Join-Path $frontendDist "*") -Destination $htmlRoot -Recurse -Force
Copy-Item -Path (Join-Path $frontendRoot "agent-contro-plane\dist") -Destination (Join-Path $htmlRoot "agent") -Recurse -Force
Copy-Item -Path (Join-Path $frontendRoot "md-data-hub\dist") -Destination (Join-Path $htmlRoot "data") -Recurse -Force
Copy-Item -Path (Join-Path $frontendRoot "personnel-web\dist") -Destination (Join-Path $htmlRoot "personnel") -Recurse -Force

$k8sRoot = Join-Path $repoRoot "deploy\demo\k8s"
Copy-Item -LiteralPath (Join-Path $k8sRoot "00-namespace-rbac.yaml") `
    -Destination (Join-Path $packageRoot "k8s\00-namespace-rbac.yaml") -Force

$appsContent = Get-Content -LiteralPath (Join-Path $k8sRoot "20-apps.yaml") -Raw
$appsContent = $appsContent `
    -replace 'md-iam:v[0-9A-Za-z.-]+', "md-iam:$Tag" `
    -replace 'md-gateway:v[0-9A-Za-z.-]+', "md-gateway:$Tag" `
    -replace 'md-agent-platform:v[0-9A-Za-z.-]+', "md-agent-platform:$Tag" `
    -replace 'md-personnel-platform:v[0-9A-Za-z.-]+', "md-personnel-platform:$Tag"
$appDocs = $appsContent -split '(?m)^---\s*$'
$serviceDocs = @{
    "md-iam.yaml" = @("md-iam")
    "md-gateway.yaml" = @("md-gateway")
    "md-personnel-platform.yaml" = @("md-personnel-platform")
    "md-agent-platform.yaml" = @("md-agent-workspace", "md-agent-platform")
}
foreach ($entry in $serviceDocs.GetEnumerator()) {
    $selected = $appDocs | Where-Object {
        $name = [regex]::Match($_, '(?m)^  name:\s*(\S+)').Groups[1].Value
        $entry.Value -contains $name
    }
    if (-not $selected) {
        throw "No Kubernetes documents selected for $($entry.Key)"
    }
    $rendered = ($selected -join "`n---`n").Trim() + "`n"
    Set-Content -LiteralPath (Join-Path $packageRoot "k8s\$($entry.Key)") `
        -Value $rendered -NoNewline -Encoding utf8
}

$frontendContent = Get-Content -LiteralPath (Join-Path $k8sRoot "30-frontend.yaml") -Raw
$frontendContent = $frontendContent -replace 'md-frontend:v[0-9A-Za-z.-]+', "md-frontend:$Tag"
Set-Content -LiteralPath (Join-Path $packageRoot "k8s\md-frontend.yaml") `
    -Value $frontendContent -NoNewline -Encoding utf8

if (Test-Path -LiteralPath $archivePath) {
    Remove-Item -LiteralPath $archivePath -Force
}
tar.exe -czf $archivePath -C $stageRoot $packageName

$hash = Get-FileHash -LiteralPath $archivePath -Algorithm SHA256
$sizeMb = [math]::Round((Get-Item -LiteralPath $archivePath).Length / 1MB, 1)

[pscustomobject]@{
    Archive = $archivePath
    SizeMB = $sizeMb
    SHA256 = $hash.Hash
}
