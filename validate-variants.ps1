$ErrorActionPreference = 'Stop'
Push-Location -LiteralPath $PSScriptRoot
try {
    [xml]$projectPom = Get-Content -LiteralPath 'pom.xml' -Raw
    $version = $projectPom.project.version
    $variants = @(@('zh_CN','bundled'), @('en_US','bundled'), @('zh_CN','paper'), @('en_US','paper'))
    $required = @('config.yml','groups.yml','permissions.yml','gui/java.yml','gui/bedrock.yml')
    $jarRequired = $required + @('plugin.yml','lang/en_US.yml','lang/zh_CN.yml')
    New-Item -ItemType Directory -Force -Path 'validation-artifacts' | Out-Null
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    $results = @()
    foreach ($variant in $variants) {
        $lang = $variant[0]; $mode = $variant[1]
        $dir = if ($lang -eq 'en_US') { 'src/main/config/en_US' } else { 'src/main/resources' }
        $missing = @($required | Where-Object { !(Test-Path -LiteralPath (Join-Path $dir $_) -PathType Leaf) })
        if ($missing.Count -gt 0) { throw "${lang}: missing business configuration: $($missing -join ', ')" }
        $arguments = @('-B','-ntp',"-Dmcai.config.directory=$dir",'clean','package')
        if ($mode -eq 'paper') { $arguments = @('-Ppaper-libraries') + $arguments }
        $log = "validation-artifacts/$lang-$mode.log"
        Write-Output "Building $lang / $mode"
        try {
            $ErrorActionPreference = 'Continue'
            & mvn @arguments *> $log
            $buildExit = $LASTEXITCODE
        } finally { $ErrorActionPreference = 'Stop' }
        if ($buildExit -ne 0) { throw "${lang}/${mode}: Maven failed with exit $buildExit; see $log" }
        $jars = @(Get-ChildItem -LiteralPath target -Filter 'mcai-*.jar' -File |
            Where-Object { $_.Name -notmatch '^(original-)|-(sources|javadoc)\.jar$' })
        if ($jars.Count -ne 1) { throw "${lang}/${mode}: expected exactly one plugin JAR, found $($jars.Count)" }
        $artifact = $jars[0].FullName
        $zip = [System.IO.Compression.ZipFile]::OpenRead($artifact)
        try {
            $entries = @($zip.Entries | ForEach-Object FullName)
            foreach ($name in $jarRequired) {
                if (@($entries | Where-Object { $_ -ceq $name }).Count -ne 1) {
                    throw "${lang}/${mode}: expected exactly one JAR entry: $name"
                }
            }
            foreach ($name in $required) {
                $reader = [IO.StreamReader]::new($zip.GetEntry($name).Open(), [Text.Encoding]::UTF8)
                try { $actual = $reader.ReadToEnd() } finally { $reader.Dispose() }
                $expected = [IO.File]::ReadAllText((Join-Path $PWD (Join-Path $dir $name)))
                if ($actual -cne $expected) { throw "${lang}/${mode}: packaged $name differs from selected language source" }
            }
            $bundlesGson = @($entries | Where-Object { $_ -eq 'cn/xiaobingkuai123/mcai/internal/gson/Gson.class' }).Count -gt 0
            $bundlesSqlite = $entries -contains 'org/sqlite/JDBC.class'
            if (($mode -eq 'bundled') -ne $bundlesGson -or ($mode -eq 'bundled') -ne $bundlesSqlite) {
                throw "${lang}/${mode}: dependency packaging does not match selected mode"
            }
        } finally { $zip.Dispose() }
        $destination = "validation-artifacts/mcai-$version-$mode-$lang.jar"
        Copy-Item -LiteralPath $artifact -Destination $destination -Force
        $results += "$lang/$mode PASS; eight required resources unique; five configs match source; dependencies verified; $destination"
        Write-Output $results[-1]
    }
    $results | Set-Content -Encoding UTF8 'validation-artifacts/summary.txt'
} finally { Pop-Location }
