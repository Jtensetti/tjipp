// A separate resource group for each environment. No subscription-wide assignments.
targetScope = 'subscription'

@allowed([
  'production'
  'validation'
])
param environment string

var region = 'swedencentral'
var groupName = 'tjipp-${environment}-se'
resource group 'Microsoft.Resources/resourceGroups@2024-03-01' = {
  name: groupName
  location: region
  tags: {
    application: 'Tjipp'
    environment: environment
  }
}

// Indexed is Microsoft's policy mode for regional resources supporting tags.
// No default exemption for global or North Europe.
resource locationRule 'Microsoft.Authorization/policyDefinitions@2023-04-01' = {
  name: 'tjipp-se-locations-v1'
  properties: {
    policyType: 'Custom'
    mode: 'Indexed'
    displayName: 'Tjipp – tillåt endast Sweden Central'
    policyRule: {
      if: {
        field: 'location'
        notEquals: region
      }
      then: {
        effect: 'deny'
      }
    }
  }
}

resource storageRule 'Microsoft.Authorization/policyDefinitions@2023-04-01' = {
  name: 'tjipp-se-storage-v1'
  properties: {
    policyType: 'Custom'
    mode: 'All'
    displayName: 'Tjipp – begränsa lagringskonton till LRS och ZRS'
    policyRule: {
      if: {
        allOf: [
          {
            field: 'type'
            equals: 'Microsoft.Storage/storageAccounts'
          }
          {
            field: 'Microsoft.Storage/storageAccounts/sku.name'
            notIn: [
              'Standard_LRS'
              'Standard_ZRS'
              'Premium_LRS'
              'Premium_ZRS'
            ]
          }
        ]
      }
      then: {
        effect: 'deny'
      }
    }
  }
}

module restrict 'restrict.bicep' = {
  name: 'tjipp-se-policies'
  scope: group
  params: {
    locationPolicyId: locationRule.id
    storagePolicyId: storageRule.id
  }
}

output groupId string = group.id
