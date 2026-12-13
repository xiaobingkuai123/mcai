param([string]$Language, [string]$Mode)

$ErrorActionPreference = 'Stop'
$languages = @('en_US', 'zh_CN')
$modes = @('bundled', 'paper')
$text = @{
    zh_CN = @{
        Heading = 'McAI 编译工具'
        LanguageTitle = '[1/2] 配置文件注释语言'
        DependencyTitle = '[2/2] Gson 和 SQLite 依赖'
        Languages = @('英文', '简体中文')
        Dependencies = @('自包含（将依赖打包进 JAR）', '由 Paper / Folia 启动时下载')
        Navigation = '↑ / ↓ 选择 · Enter 确认 · Q 退出'
        BackHint = ' · B 返回'
        LanguageLabel = '注释语言'
        MissingConfig = '找不到所选的五份业务配置文件（config.yml、groups.yml、permissions.yml、gui/java.yml、gui/bedrock.yml）。'
        MissingMaven = '找不到 Maven（mvn），请确认它已加入 PATH。'
        Building = '正在编译 McAI'
        BuildSuccess = '编译成功。插件 JAR：{0}'
        BuildLog = '构建日志：{0}'
        MissingArtifact = '未能在 target 中找到唯一的 McAI 插件 JAR。'
        BuildFailure = '编译失败（退出码：{0}）。'
        ExitPrompt = '按 Enter 退出。'
    }
    en_US = @{
        Heading = 'McAI Build'
        LanguageTitle = '[1/2] Configuration comment language'
        DependencyTitle = '[2/2] Gson and SQLite dependencies'
        Languages = @('English', 'Simplified Chinese')
        Dependencies = @('Bundle dependencies in the JAR', 'Download on Paper / Folia startup')
        Navigation = '↑ / ↓ Select · Enter Confirm · Q Quit'
        BackHint = ' · B Back'
        LanguageLabel = 'Comment language'
        MissingConfig = 'One or more selected business configuration files were not found (config.yml, groups.yml, permissions.yml, gui/java.yml, gui/bedrock.yml).'
        MissingMaven = 'Maven (mvn) was not found on PATH.'
        Building = 'Building McAI'
        BuildSuccess = 'Build succeeded. Plugin JAR: {0}'
        BuildLog = 'Build log: {0}'
        MissingArtifact = 'Expected exactly one McAI plugin JAR in target.'
        BuildFailure = 'Build failed (exit code: {0}).'
        ExitPrompt = 'Press Enter to exit.'
    }
}

function Show-Menu([hashtable]$Ui, [bool]$ChoosingLanguage, [int]$LanguageIndex, [int]$Selected) {
    [Console]::Clear()
    [Console]::WriteLine("$($Ui.Heading)`n")
    $hint = $Ui.Navigation
    if ($ChoosingLanguage) {
        [Console]::WriteLine("$($Ui.LanguageTitle)`n")
        $options = $Ui.Languages
    } else {
        [Console]::WriteLine("$($Ui.DependencyTitle)`n")
        [Console]::WriteLine(('  {0}: {1}' -f $Ui.LanguageLabel, $Ui.Languages[$LanguageIndex]))
        [Console]::WriteLine()
        $options = $Ui.Dependencies
        $hint += $Ui.BackHint
    }
    for ($i = 0; $i -lt $options.Count; $i++) {
        $marker = if ($i -eq $Selected) { '  > ' } else { '    ' }
        [Console]::WriteLine($marker + $options[$i])
    }
    [Console]::WriteLine("`n  $hint")
}

function Show-Usage {
    [Console]::Error.WriteLine('Usage: build.bat {zh_CN|en_US} {bundled|paper}')
}

if ($args.Count -gt 0 -or (!$Language -xor !$Mode)) {
    Show-Usage
    exit 2
}

$interactive = !$Language
if ($interactive) {
    if ([Console]::IsInputRedirected -or [Console]::IsOutputRedirected) {
        Show-Usage
        exit 2
    }
    $choosingLanguage = $true
    $languageIndex = 0
    $modeIndex = 0
    while (!$Mode) {
        $selected = if ($choosingLanguage) { $languageIndex } else { $modeIndex }
        Show-Menu $text[$languages[$languageIndex]] $choosingLanguage $languageIndex $selected
        $key = [Console]::ReadKey($true).Key
        if ($key -eq 'Q') { exit 130 }
        if ($key -eq 'B') { $choosingLanguage = $true }
        if ($key -eq 'UpArrow' -or $key -eq 'DownArrow') {
            if ($choosingLanguage) { $languageIndex = 1 - $languageIndex }
            else { $modeIndex = 1 - $modeIndex }
        }
        if ($key -eq 'Enter') {
            if ($choosingLanguage) {
                $choosingLanguage = $false
            } else {
                $Language = $languages[$languageIndex]
                $Mode = $modes[$modeIndex]
            }
        }
    }
}

switch -CaseSensitive ($Language) {
    'zh_CN' { $configDir = 'src/main/resources' }
    'en_US' { $configDir = 'src/main/config/en_US' }
    default { Show-Usage; exit 2 }
}
$ui = $text[$Language]
$profile = @()
switch -CaseSensitive ($Mode) {
    'bundled' { $modeIndex = 0 }
    'paper' { $modeIndex = 1; $profile = @('-Ppaper-libraries') }
    default { Show-Usage; exit 2 }
}

$status = 1
$buildLog = $null
$artifact = $null
Push-Location -LiteralPath $PSScriptRoot
try {
    $requiredConfigs = @('config.yml', 'groups.yml', 'permissions.yml', 'gui/java.yml', 'gui/bedrock.yml')
    $missingConfigs = @($requiredConfigs | Where-Object { !(Test-Path -LiteralPath (Join-Path $configDir $_) -PathType Leaf) })
    if ($missingConfigs.Count -gt 0) {
        [Console]::Error.WriteLine($ui.MissingConfig)
        [Console]::Error.WriteLine(('Missing: ' + ($missingConfigs -join ', ')))
    } elseif (!(Get-Command mvn -ErrorAction SilentlyContinue)) {
        [Console]::Error.WriteLine($ui.MissingMaven)
    } else {
        $buildLog = (New-TemporaryFile).FullName
        [Console]::WriteLine("`n$($ui.Building) | $Language | $($ui.Dependencies[$modeIndex])`n")
        try {
            # Windows PowerShell can turn native stderr into non-terminating error records.
            $ErrorActionPreference = 'Continue'
            $PSNativeCommandUseErrorActionPreference = $false
            & mvn -B -ntp @profile "-Dmcai.config.directory=$configDir" clean package 2>&1 |
                ForEach-Object { $_.ToString() } | Tee-Object -FilePath $buildLog -ErrorAction Stop
            $status = $LASTEXITCODE
        } finally {
            $ErrorActionPreference = 'Stop'
        }
        if ($status -eq 0) {
            $jars = @(Get-ChildItem -LiteralPath target -Filter 'mcai-*.jar' -File -ErrorAction SilentlyContinue |
                Where-Object { $_.Name -notmatch '-(sources|javadoc)\.jar$' })
            if ($jars.Count -ne 1) {
                throw $ui.MissingArtifact
            }
            $artifact = $jars[0].FullName
        }
    }
} catch {
    $status = 1
    [Console]::Error.WriteLine($_.Exception.Message)
} finally {
    Pop-Location
}

if ($artifact) {
    Remove-Item -LiteralPath $buildLog -ErrorAction SilentlyContinue
    [Console]::WriteLine("`n$($ui.BuildSuccess -f $artifact)")
} elseif ($buildLog) {
    [Console]::Error.WriteLine("`n$($ui.BuildFailure -f $status)")
    [Console]::Error.WriteLine($ui.BuildLog -f $buildLog)
}
if ($interactive) {
    [Console]::WriteLine($ui.ExitPrompt)
    $null = [Console]::ReadLine()
}
exit $status
