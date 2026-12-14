#!/usr/bin/env bats
# Bedrock Guardrails Compatibility Test
#
# Verifies aws_bedrock_guardrail with content, topic, sensitive-information and word
# policies plus tags applies, that a second plan is clean (no computed-field drift), that
# changing blocked_input_messaging updates the guardrail in place, that
# aws_bedrock_guardrail_version, aws_bedrock_guardrail_resource_policy and
# aws_bedrock_enforced_guardrail_configuration apply against the guardrail's ARN, and that
# destroy removes everything so GetGuardrail answers ResourceNotFoundException.

GUARDRAIL_NAME="floci-tf-guardrail"
UPDATED_MESSAGE="Updated: this request is blocked."

setup_file() {
    load 'test_helper/common-setup'

    BG_TF_DIR="$(cd "$(dirname "$BATS_TEST_FILENAME")/bedrock-guardrail-tf" && pwd)"
    cd "$BG_TF_DIR"

    echo "# === Bedrock Guardrail Test ===" >&3
    echo "# Endpoint: $FLOCI_ENDPOINT" >&3
    echo "# Config: $BG_TF_DIR" >&3

    find .terraform -mindepth 1 -delete 2>/dev/null || true
    rm -f .terraform.lock.hcl terraform.tfstate terraform.tfstate.backup 2>/dev/null || true

    echo "# --- terraform init ---" >&3
    run terraform init -input=false -no-color
    if [ "$status" -ne 0 ]; then
        echo "# terraform init failed: $output" >&3
        return 1
    fi

    echo "# --- terraform apply ---" >&3
    run terraform apply -var="endpoint=${FLOCI_ENDPOINT}" -input=false -auto-approve -no-color
    if [ "$status" -ne 0 ]; then
        echo "# terraform apply failed: $output" >&3
        return 1
    fi
}

teardown_file() {
    load 'test_helper/common-setup'

    BG_TF_DIR="$(cd "$(dirname "$BATS_TEST_FILENAME")/bedrock-guardrail-tf" && pwd)"
    cd "$BG_TF_DIR"

    terraform destroy -var="endpoint=${FLOCI_ENDPOINT}" -var="create_version=true" \
        -input=false -auto-approve -no-color || true
    find .terraform -mindepth 1 -delete 2>/dev/null || true
    rm -f .terraform.lock.hcl terraform.tfstate terraform.tfstate.backup 2>/dev/null || true
}

setup() {
    load 'test_helper/common-setup'
    BG_TF_DIR="$(cd "$(dirname "$BATS_TEST_FILENAME")/bedrock-guardrail-tf" && pwd)"
}

@test "Bedrock guardrail: apply reports a READY DRAFT guardrail and its ARN" {
    GUARDRAIL_ID=$(terraform -chdir="$BG_TF_DIR" output -raw guardrail_id)
    GUARDRAIL_ARN=$(terraform -chdir="$BG_TF_DIR" output -raw guardrail_arn)
    assert_equal "$(terraform -chdir="$BG_TF_DIR" output -raw guardrail_status)" "READY"
    assert_equal "$(terraform -chdir="$BG_TF_DIR" output -raw guardrail_version)" "DRAFT"
    [[ "$GUARDRAIL_ARN" =~ ^arn:aws:bedrock:us-east-1:[0-9]{12}:guardrail/${GUARDRAIL_ID}$ ]]
}

@test "Bedrock guardrail: policies and tags round-trip through GetGuardrail" {
    GUARDRAIL_ID=$(terraform -chdir="$BG_TF_DIR" output -raw guardrail_id)
    GUARDRAIL_ARN=$(terraform -chdir="$BG_TF_DIR" output -raw guardrail_arn)

    run aws_cmd bedrock get-guardrail --guardrail-identifier "$GUARDRAIL_ID"
    assert_success
    assert_equal "$(json_get "$output" '.name')" "$GUARDRAIL_NAME"
    assert_equal "$(json_get "$output" '.wordPolicy.words[0].text')" "project-zeus"
    assert_equal "$(json_get "$output" '.wordPolicy.managedWordLists[0].type')" "PROFANITY"
    assert_equal "$(json_get "$output" '.topicPolicy.topics[0].name')" "investment-advice"
    assert_equal "$(json_get "$output" '.sensitiveInformationPolicy.piiEntities[0].action')" "ANONYMIZE"
    assert_equal "$(json_get "$output" '.sensitiveInformationPolicy.regexes[0].pattern')" "TCK-[0-9]{6}"
    assert_equal "$(json_get "$output" '[.contentPolicy.filters[].type] | sort | join(",")')" "HATE,VIOLENCE"

    run aws_cmd bedrock list-tags-for-resource --resource-arn "$GUARDRAIL_ARN"
    assert_success
    assert_equal "$(json_get "$output" '[.tags[] | "\(.key)=\(.value)"] | sort | join(",")')" "Owner=platform,Stage=test"
}

@test "Bedrock guardrail: second plan reports no changes" {
    cd "$BG_TF_DIR"
    run terraform plan -var="endpoint=${FLOCI_ENDPOINT}" -input=false -no-color -detailed-exitcode
    assert_success
    assert_output --partial "No changes"
}

@test "Bedrock guardrail: changing blocked_input_messaging updates in place" {
    cd "$BG_TF_DIR"
    GUARDRAIL_ID_BEFORE=$(terraform output -raw guardrail_id)

    run terraform apply -var="endpoint=${FLOCI_ENDPOINT}" -var="blocked_input_messaging=${UPDATED_MESSAGE}" \
        -input=false -auto-approve -no-color
    assert_success
    assert_output --partial "0 added, 1 changed, 0 destroyed"

    assert_equal "$(terraform output -raw guardrail_id)" "$GUARDRAIL_ID_BEFORE"
    run aws_cmd bedrock get-guardrail --guardrail-identifier "$GUARDRAIL_ID_BEFORE" \
        --query blockedInputMessaging --output text
    assert_success
    assert_output "$UPDATED_MESSAGE"

    run terraform plan -var="endpoint=${FLOCI_ENDPOINT}" -var="blocked_input_messaging=${UPDATED_MESSAGE}" \
        -input=false -no-color -detailed-exitcode
    assert_success
    assert_output --partial "No changes"
}

@test "Bedrock guardrail: version, resource policy and enforced configuration apply by ARN" {
    cd "$BG_TF_DIR"
    GUARDRAIL_ID=$(terraform output -raw guardrail_id)

    run terraform apply -var="endpoint=${FLOCI_ENDPOINT}" -var="blocked_input_messaging=${UPDATED_MESSAGE}" \
        -var="create_version=true" -input=false -auto-approve -no-color
    assert_success
    assert_output --partial "3 added, 0 changed, 0 destroyed"

    assert_equal "$(terraform output -raw published_version)" "1"
    [ -n "$(terraform output -raw enforced_config_id)" ]

    run aws_cmd bedrock get-guardrail --guardrail-identifier "$GUARDRAIL_ID" --guardrail-version 1 \
        --query "[version, blockedInputMessaging]" --output text
    assert_success
    assert_output "1	${UPDATED_MESSAGE}"

    run terraform plan -var="endpoint=${FLOCI_ENDPOINT}" -var="blocked_input_messaging=${UPDATED_MESSAGE}" \
        -var="create_version=true" -input=false -no-color -detailed-exitcode
    assert_success
    assert_output --partial "No changes"
}

@test "Bedrock guardrail: destroy removes the guardrail and its versions" {
    cd "$BG_TF_DIR"
    GUARDRAIL_ID=$(terraform output -raw guardrail_id)

    run terraform destroy -var="endpoint=${FLOCI_ENDPOINT}" -var="blocked_input_messaging=${UPDATED_MESSAGE}" \
        -var="create_version=true" -input=false -auto-approve -no-color
    assert_success
    assert_output --partial "Destroy complete! Resources: 4 destroyed."

    run aws_cmd bedrock get-guardrail --guardrail-identifier "$GUARDRAIL_ID"
    assert_failure
    assert_output --partial "ResourceNotFoundException"

    run aws_cmd bedrock list-guardrails --query "guardrails[?name=='${GUARDRAIL_NAME}'] | length(@)" --output text
    assert_success
    assert_output "0"
}
