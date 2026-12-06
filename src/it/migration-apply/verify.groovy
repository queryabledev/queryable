def entity = new File(basedir, 'src/main/java/example/HelperCustomer.java').text
def resource = new File(basedir, 'src/main/java/example/HelperCustomerService.java').text
def helper = new File(basedir, 'src/main/java/example/HelperCustomerFilters.java').text
assert entity.contains('io.quarkiverse.queryable.runtime.Q;')
assert !entity.contains('@FilterDef(name = "HelperCustomer.obj.name"')
assert entity.contains('@FilterDef(name = "HelperCustomer.window"')
assert resource.contains('QueryableResource<HelperCustomer, Long>')
assert resource.contains('HelperCustomerFilters.apply(context')
assert helper.contains('QueryableContext<example.HelperCustomer, java.lang.Long>')
def owned = new File(basedir, 'src/main/java/example/OwnedWidgetService.java').text
def ownedEntity = new File(basedir, 'src/main/java/example/OwnedWidget.java').text
assert owned.contains('QueryableResource<OwnedWidget, String>')
assert owned.contains('context.filter("OwnedWidget.owner.visible"')
assert owned.contains('OwnedWidgetOwnerFilter.find')
assert ownedEntity.contains("(owner = :owner OR owner = 'ALL')")
assert !owned.contains('getId(')
def nativeCustomer = new File(basedir, 'src/main/java/example/NativeCustomerService.java').text
assert !nativeCustomer.contains('getId(')
assert nativeCustomer.contains('(customer).id')
assert nativeCustomer.contains('QueryableRsListener<NativeCustomer>')
assert nativeCustomer.contains('@PrePersist')
assert nativeCustomer.contains('@PreUpdate')
