module org.lattejava.database.tests {
  requires java.sql;
  requires org.lattejava.database;
  requires org.testng;

  opens org.lattejava.database.tests to org.testng;
}
