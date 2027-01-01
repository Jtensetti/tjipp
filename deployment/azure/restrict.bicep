targetScope = 'resourceGroup'

param locationPolicyId string
param storagePolicyId string

resource locationAssignment 'Microsoft.Authorization/policyAssignments@2024-04-01' = {
  name: 'tjipp-se-location'
  properties: {
    policyDefinitionId: locationPolicyId
    enforcementMode: 'Default'
  }
}

resource storageAssignment 'Microsoft.Authorization/policyAssignments@2024-04-01' = {
  name: 'tjipp-se-storage'
  properties: {
    policyDefinitionId: storagePolicyId
    enforcementMode: 'Default'
  }
}
