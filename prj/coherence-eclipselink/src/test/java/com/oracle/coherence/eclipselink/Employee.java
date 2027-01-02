/*
 * Copyright (c) 2027, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.oracle.coherence.eclipselink;

/**
 * Entity used by the coordination tests.
 */
public class Employee
    {
    private long id;

    private String salary;

    public long getId()
        {
        return id;
        }

    public void setId(long id)
        {
        this.id = id;
        }

    public String getSalary()
        {
        return salary;
        }

    public void setSalary(String salary)
        {
        this.salary = salary;
        }
    }
