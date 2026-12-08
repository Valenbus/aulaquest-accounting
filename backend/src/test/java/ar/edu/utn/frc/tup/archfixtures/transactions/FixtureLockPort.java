package ar.edu.utn.frc.tup.archfixtures.transactions;

/** Un puerto cuyo metodo toma un lock pesimista, como los lock* de los repositorios. */
public class FixtureLockPort {

    public String lockById(String id) {
        return id;
    }
}
