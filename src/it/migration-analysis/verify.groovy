def log = new File(basedir, 'build.log').text
assert log.contains('Candidate extension version: 3.18')
assert log.contains('POM rewrite blocked: Expected exactly one explicitly declared Quarkus platform BOM')
assert log.contains('Lifecycle method: preUpdate')
assert log.contains('Analysis only: no files were changed')
def source = new File(basedir, 'src/main/java/example/CustomerServiceRs.java').text
assert source.contains('extends RsRepositoryServiceV3<Customer, String>')
assert source.contains('return customer;')
assert !new File(basedir, 'target/generated-sources').exists()
