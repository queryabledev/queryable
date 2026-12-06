package example;

class CustomerServiceRs extends RsRepositoryServiceV3<Customer, String> {
    protected Customer preUpdate(Customer customer) {
        return customer;
    }
}
