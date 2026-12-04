#!/usr/bin/env bash
set -euo pipefail

cd -- "$(dirname -- "${BASH_SOURCE[0]}")"

languages=(zh_CN en_US)
modes=(bundled paper)

set_text() {
    if [[ $1 == zh_CN ]]; then
        heading='McAI 编译工具'
        language_title='[1/2] 配置文件注释语言'
        dependency_title='[2/2] Gson 和 SQLite 依赖'
        language_options=('简体中文' '英文')
        dependency_options=('自包含（将依赖打包进 JAR）' '由 Paper / Folia 启动时下载')
        navigation='↑ / ↓ 选择 · Enter 确认 · Q 退出'
        back_hint=' · B 返回'
        language_label='注释语言'
        missing_config='找不到所选的 config.yml。'
        missing_maven='找不到 Maven（mvn），请确认它已加入 PATH。'
        building='正在编译 McAI'
        build_success='编译成功。'
        build_failure='编译失败（退出码：%s）。'
        exit_prompt='按 Enter 退出。'
    else
        heading='McAI Build'
        language_title='[1/2] Configuration comment language'
        dependency_title='[2/2] Gson and SQLite dependencies'
        language_options=('Simplified Chinese' 'English')
        dependency_options=('Bundle dependencies in the JAR' 'Download on Paper / Folia startup')
        navigation='↑ / ↓ Select · Enter Confirm · Q Quit'
        back_hint=' · B Back'
        language_label='Comment language'
        missing_config='Selected config.yml was not found.'
        missing_maven='Maven (mvn) was not found on PATH.'
        building='Building McAI'
        build_success='Build succeeded.'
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
    local step=language language_index=1 mode_index=0 key sequence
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

run_build() {
    if [[ ! -f "$config_dir/config.yml" ]]; then
        printf '%s\n' "$missing_config" >&2
        return 1
    fi
    if ! command -v mvn >/dev/null 2>&1; then
        printf '%s\n' "$missing_maven" >&2
        return 1
    fi
    printf '\n%s | %s | %s\n\n' "$building" "$language" "${dependency_options[mode_index]}"
    mvn -B -ntp "${profile[@]}" "-Dmcai.config.directory=$config_dir" clean package
}

status=0
run_build || status=$?
if $interactive; then
    if (( status == 0 )); then
        printf '\n%s\n' "$build_success"
    else
        printf "\n$build_failure\n" "$status" >&2
    fi
    printf '%s\n' "$exit_prompt"
    IFS= read -r || :
fi
exit "$status"
