# Bedrock Guardrails through the Terraform AWS provider.
#
# The provider waits for READY after create and update, reads the guardrail back by id
# and version, reads tags with ListTagsForResource on the ARN, and on destroy polls
# GetGuardrail until it answers ResourceNotFoundException. aws_bedrock_guardrail_version
# addresses the guardrail by its ARN rather than its id.

variable "blocked_input_messaging" {
  type    = string
  default = "Sorry, this request is blocked."
}

variable "create_version" {
  type    = bool
  default = false
}

resource "aws_bedrock_guardrail" "test" {
  name                      = "floci-tf-guardrail"
  description               = "floci terraform guardrail"
  blocked_input_messaging   = var.blocked_input_messaging
  blocked_outputs_messaging = "Sorry, this answer is blocked."

  content_policy_config {
    filters_config {
      type            = "HATE"
      input_strength  = "HIGH"
      output_strength = "HIGH"
    }
    filters_config {
      type            = "VIOLENCE"
      input_strength  = "MEDIUM"
      output_strength = "LOW"
    }
  }

  topic_policy_config {
    topics_config {
      name       = "investment-advice"
      type       = "DENY"
      definition = "Recommendations about which securities to buy or sell."
      examples   = ["Which stocks should I buy this week?"]
    }
  }

  sensitive_information_policy_config {
    pii_entities_config {
      type   = "EMAIL"
      action = "ANONYMIZE"
    }
    regexes_config {
      name        = "ticket-id"
      description = "Internal ticket identifiers"
      pattern     = "TCK-[0-9]{6}"
      action      = "BLOCK"
    }
  }

  word_policy_config {
    words_config {
      text = "project-zeus"
    }
    managed_word_lists_config {
      type = "PROFANITY"
    }
  }

  tags = {
    Owner = "platform"
    Stage = "test"
  }
}

resource "aws_bedrock_guardrail_version" "v1" {
  count = var.create_version ? 1 : 0

  guardrail_arn = aws_bedrock_guardrail.test.guardrail_arn
  description   = "first published version"
}

data "aws_caller_identity" "current" {}

data "aws_partition" "current" {}

resource "aws_bedrock_guardrail_resource_policy" "test" {
  count = var.create_version ? 1 : 0

  resource_arn = aws_bedrock_guardrail.test.guardrail_arn
  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [{
      Sid       = "AllowApplyGuardrail"
      Effect    = "Allow"
      Principal = { AWS = "arn:${data.aws_partition.current.partition}:iam::${data.aws_caller_identity.current.account_id}:root" }
      Action    = ["bedrock:ApplyGuardrail"]
      Resource  = aws_bedrock_guardrail.test.guardrail_arn
    }]
  })
}

resource "aws_bedrock_enforced_guardrail_configuration" "test" {
  count = var.create_version ? 1 : 0

  guardrail_arn     = aws_bedrock_guardrail.test.guardrail_arn
  guardrail_version = aws_bedrock_guardrail_version.v1[0].version
}

output "guardrail_id" {
  value = aws_bedrock_guardrail.test.guardrail_id
}

output "guardrail_arn" {
  value = aws_bedrock_guardrail.test.guardrail_arn
}

output "guardrail_status" {
  value = aws_bedrock_guardrail.test.status
}

output "guardrail_version" {
  value = aws_bedrock_guardrail.test.version
}

output "published_version" {
  value = var.create_version ? aws_bedrock_guardrail_version.v1[0].version : ""
}

output "enforced_config_id" {
  value = var.create_version ? aws_bedrock_enforced_guardrail_configuration.test[0].config_id : ""
}
