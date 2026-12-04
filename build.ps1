param([string]$Language, [string]$Mode)

$ErrorActionPreference = 'Stop'
$languages = @('zh_CN', 'en_US')
$modes = @('bundled', 'paper')
$text = @{
    zh_CN = @{
        Heading = 'McAI 编译工具'
        LanguageTitle = '[1/2] 配置文件注释语言'
        DependencyTitle = '[2/2] Gson 和 SQLite 依赖'
        Languages = @('简体中文', '英文')
        Dependencies = @('自包含（将依赖打包进 JAR）', '由 Paper / Folia 启动时下载')
        Navigation = '↑ / ↓ 选择 · Enter 确认 · Q 退出'
        BackHint = ' · B 返回'
        LanguageLabel = '注释语言'
        MissingConfig = '找不到所选的 config.yml。'
        MissingMaven = '找不到 Maven（mvn），请确认它已加入 PATH。'
        Building = '正在编译 McAI'
        BuildSuccess = '编译成功。'
        BuildFailure = '编译失败（退出码：{0}）。'
        ExitPrompt = '按 Enter 退出。'
    }
    en_US = @{
        Heading = 'McAI Build'
        LanguageTitle = '[1/2] Configuration comment language'
        DependencyTitle = '[2/2] Gson and SQLite dependencies'
        Languages = @('Simplified Chinese', 'English')
        Dependencies = @('Bundle dependencies in the JAR', 'Download on Paper / Folia startup')
        Navigation = '↑ / ↓ Select · Enter Confirm · Q Quit'
        BackHint = ' · B Back'
        LanguageLabel = 'Comment language'
        MissingConfig = 'Selected config.yml was not found.'
        MissingMaven = 'Maven (mvn) was not found on PATH.'
        Building = 'Building McAI'
        BuildSuccess = 'Build succeeded.'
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
Push-Location -LiteralPath $PSScriptRoot
try {
    if (!(Test-Path -LiteralPath "$configDir/config.yml" -PathType Leaf)) {
        [Console]::Error.WriteLine($ui.MissingConfig)
    } elseif (!(Get-Command mvn -ErrorAction SilentlyContinue)) {
        [Console]::Error.WriteLine($ui.MissingMaven)
    } else {
        [Console]::WriteLine("`n$($ui.Building) | $Language | $($ui.Dependencies[$modeIndex])`n")
        & mvn -B -ntp @profile "-Dmcai.config.directory=$configDir" clean package
        $status = $LASTEXITCODE
    }
} catch {
    [Console]::Error.WriteLine($_.Exception.Message)
} finally {
    Pop-Location
}

if ($interactive) {
    if ($status -eq 0) {
        [Console]::WriteLine("`n$($ui.BuildSuccess)")
    } else {
        [Console]::Error.WriteLine("`n$($ui.BuildFailure -f $status)")
    }
    [Console]::WriteLine($ui.ExitPrompt)
    $null = [Console]::ReadLine()
}
exit $status
