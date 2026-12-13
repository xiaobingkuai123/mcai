#!/usr/bin/env bash
set -euo pipefail

cd -- "$(dirname -- "${BASH_SOURCE[0]}")"

languages=(en_US zh_CN)
modes=(bundled paper)

set_text() {
    if [[ $1 == zh_CN ]]; then
        heading='McAI 编译工具'
        language_title='[1/2] 配置文件注释语言'
        dependency_title='[2/2] Gson 和 SQLite 依赖'
        language_options=('英文' '简体中文')
        dependency_options=('自包含（将依赖打包进 JAR）' '由 Paper / Folia 启动时下载')
        navigation='↑ / ↓ 选择 · Enter 确认 · Q 退出'
        back_hint=' · B 返回'
        language_label='注释语言'
        missing_config='找不到所选的五份业务配置文件（config.yml、groups.yml、permissions.yml、gui/java.yml、gui/bedrock.yml）。'
        missing_maven='找不到 Maven（mvn），请确认它已加入 PATH。'
        building='正在编译 McAI'
        build_success='编译成功。插件 JAR：'
        build_log_label='构建日志：'
        missing_artifact='未能在 target 中找到唯一的 McAI 插件 JAR。'
        build_failure='编译失败（退出码：%s）。'
        exit_prompt='按 Enter 退出。'
    else
        heading='McAI Build'
        language_title='[1/2] Configuration comment language'
        dependency_title='[2/2] Gson and SQLite dependencies'
        language_options=('English' 'Simplified Chinese')
        dependency_options=('Bundle dependencies in the JAR' 'Download on Paper / Folia startup')
        navigation='↑ / ↓ Select · Enter Confirm · Q Quit'
        back_hint=' · B Back'
        language_label='Comment language'
        missing_config='One or more selected business configuration files were not found (config.yml, groups.yml, permissions.yml, gui/java.yml, gui/bedrock.yml).'
        missing_maven='Maven (mvn) was not found on PATH.'
        building='Building McAI'
        build_success='Build succeeded. Plugin JAR: '
        build_log_label='Build log: '
        missing_artifact='Expected exactly one McAI plugin JAR in target.'
        build_failure='Build failed (exit code: %s).'
        exit_prompt='Press Enter to exit.'
    fi
}

render_menu() {
    local step=$1 language_index=$2 selected=$3 index marker title hint
    local -a options
    set_text "${languages[language_index]}"
    hint=$navigation
    if [[ $step == language ]]; then
        title=$language_title
        options=("${language_options[@]}")
    else
        title=$dependency_title
        options=("${dependency_options[@]}")
        hint+=$back_hint
    fi
    printf '\033[2J\033[H%s\n\n%s\n\n' "$heading" "$title"
    if [[ $step == dependency ]]; then
        printf '  %s: %s\n\n' "$language_label" "${language_options[language_index]}"
    fi
    for index in "${!options[@]}"; do
        marker='  '
        if (( index == selected )); then marker='> '; fi
        printf '  %s%s\n' "$marker" "${options[index]}"
    done
    printf '\n  %s\n' "$hint"
}

interactive_menu() {
    local step=language language_index=0 mode_index=0 key sequence
    while true; do
        if [[ $step == language ]]; then
            render_menu "$step" "$language_index" "$language_index"
        else
            render_menu "$step" "$language_index" "$mode_index"
        fi
        IFS= read -rsn1 key || return 2
        case "$key" in
            ''|$'\r')
                if [[ $step == dependency ]]; then
                    language=${languages[language_index]}
                    mode=${modes[mode_index]}
                    return 0
                fi
                step=dependency ;;
            b|B) step=language ;;
            q|Q) return 130 ;;
            $'\e')
                if IFS= read -rsn2 -t 0.2 sequence; then
                    case "$sequence" in
                        '[A'|'[B'|'OA'|'OB')
                            if [[ $step == language ]]; then
                                language_index=$((1 - language_index))
                            else
                                mode_index=$((1 - mode_index))
                            fi ;;
                    esac
                fi ;;
        esac
    done
}

usage() { printf 'Usage: bash build.sh {zh_CN|en_US} {bundled|paper}\n' >&2; }

interactive=false
if (( $# == 0 )) && [[ -t 0 && -t 1 && ${TERM:-dumb} != dumb ]]; then
    interactive=true
    interactive_menu
elif (( $# == 2 )); then
    language=$1
    mode=$2
else
    usage
    exit 2
fi

case "$language" in
    zh_CN) config_dir=src/main/resources ;;
    en_US) config_dir=src/main/config/en_US ;;
    *) usage; exit 2 ;;
esac
set_text "$language"

profile=()
case "$mode" in
    bundled) mode_index=0 ;;
    paper) mode_index=1; profile=(-Ppaper-libraries) ;;
    *) usage; exit 2 ;;
esac

build_log=
artifact=
run_build() {
    local -a required_configs=(config.yml groups.yml permissions.yml gui/java.yml gui/bedrock.yml)
    local -a missing_configs=()
    local config_file
    for config_file in "${required_configs[@]}"; do
        [[ -f "$config_dir/$config_file" ]] || missing_configs+=("$config_file")
    done
    if (( ${#missing_configs[@]} > 0 )); then
        printf '%s\n' "$missing_config" >&2
        printf 'Missing: %s\n' "${missing_configs[*]}" >&2
        return 1
    fi
    if ! command -v mvn >/dev/null 2>&1; then
        printf '%s\n' "$missing_maven" >&2
        return 1
    fi
    printf '\n%s | %s | %s\n\n' "$building" "$language" "${dependency_options[mode_index]}"
    build_log=$(mktemp "${TMPDIR:-/tmp}/mcai-build.XXXXXXXX") || return 1
    build_log="$(cd -- "$(dirname -- "$build_log")" && pwd -P)/${build_log##*/}"
    local -a build_status jars=()
    mvn -B -ntp "${profile[@]}" "-Dmcai.config.directory=$config_dir" clean package 2>&1 | tee "$build_log"
    build_status=("${PIPESTATUS[@]}")
    if (( build_status[0] != 0 )); then
        return "${build_status[0]}"
    fi
    if (( build_status[1] != 0 )); then
        return "${build_status[1]}"
    fi
    local jar
    for jar in target/mcai-*.jar; do
        case "$jar" in
            *-sources.jar|*-javadoc.jar) continue ;;
        esac
        if [[ -f $jar ]]; then
            jars+=("$jar")
        fi
    done
    if (( ${#jars[@]} != 1 )); then
        printf '%s\n' "$missing_artifact" >&2
        return 1
    fi
    artifact="$(pwd -P)/${jars[0]}"
}

status=0
run_build || status=$?
if (( status == 0 )); then
    rm -f -- "$build_log"
    printf '\n%s%s\n' "$build_success" "$artifact"
elif [[ -n $build_log ]]; then
    printf "\n$build_failure\n" "$status" >&2
    printf '%s%s\n' "$build_log_label" "$build_log" >&2
fi
if $interactive; then
    printf '%s\n' "$exit_prompt"
    IFS= read -r || :
fi
exit "$status"
