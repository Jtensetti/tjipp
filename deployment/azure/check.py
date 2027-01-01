"""Offline regression checks for the compiled, policy-only subscription template."""
import json
from pathlib import Path
import sys


def require(condition):
    if not condition:
        raise ValueError('Unexpected policy scope, replication or resource plan')


def check(template):
    require(set(template['parameters']) == {'environment'})
    require(set(template['parameters']['environment']['allowedValues']) == {'production','validation'})
    require(template['variables']['region'] == 'swedencentral')
    group, location, storage, deployment = template['resources']
    require(group['type'] == 'Microsoft.Resources/resourceGroups')
    require(group['location'] == "[variables('region')]")
    require(deployment['type'] == 'Microsoft.Resources/deployments')
    require(deployment['resourceGroup'] == group['name'] == "[variables('groupName')]")
    for item in (location, storage):
        require(item['type'] == 'Microsoft.Authorization/policyDefinitions')
        require(item['properties']['policyRule']['then'] == {'effect':'deny'})
    require(location['properties']['mode'] == 'Indexed')
    require(location['properties']['policyRule']['if'] == {'field':'location', 'notEquals':group['location']})
    require(storage['properties']['mode'] == 'All')
    target, sku = storage['properties']['policyRule']['if']['allOf']
    require(target == {'field':'type', 'equals':'Microsoft.Storage/storageAccounts'})
    require(sku['field'] == 'Microsoft.Storage/storageAccounts/sku.name')
    require(set(sku['notIn']) == {'Standard_LRS','Standard_ZRS','Premium_LRS','Premium_ZRS'})
    params = deployment['properties']['parameters']
    bindings = deployment['properties']['template']['resources']
    require(len(bindings) == 2)
    for binding, key, policy in zip(bindings, ('locationPolicyId','storagePolicyId'), (location,storage)):
        require(binding['type'] == 'Microsoft.Authorization/policyAssignments' and 'scope' not in binding)
        require(binding['properties'] == {'enforcementMode':'Default','policyDefinitionId':f"[parameters('{key}')]"})
        require(policy['name'] in params[key]['value'])


if __name__ == '__main__':
    check(json.loads(Path(sys.argv[1]).read_text()))
    print('Sweden Central and LRS/ZRS policy plan verified offline.')
